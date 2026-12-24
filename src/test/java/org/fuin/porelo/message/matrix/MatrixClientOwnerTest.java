package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm guarded: a homeserver that restarts while a verb runs - a poll holding its sync open, a
 * setup's dozen requests - leaves its port free for another account, and a client that checked its
 * owner only once hands that account the token with its next request.
 */
class MatrixClientOwnerTest {

    private static final String HEAD =
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode";

    @TempDir private Path dir;

    private static String listening(final int port, final long uid) {
        return String.format(
                "   0: 0100007F:%04X 00000000:0000 0A 00000000:00000000 00:00000000 00000000  %d"
                        + "        0 29667 1 0000000000000000 100 0 0 10 0",
                port, uid);
    }

    @Test
    void localhostSuffixConnectsToIpv4WithoutDns() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"ok\":true}");
            final URI url = URI.create(homeserver.url().replace("127.0.0.1", "forward.localhost"));
            final MatrixClient client = new MatrixClient(new Config(url, "syt_token"));

            assertThat(client.get(RawAsk.get("/_matrix/test")).path("ok").asBoolean())
                    .as("the IPv4 loopback listener answers a localhost subdomain without DNS")
                    .isTrue();
            assertThat(homeserver.requests())
                    .as("one request reached the loopback server")
                    .hasSize(1);
        }
    }

    @Test
    void localhostSuffixRefusesAnotherOwnersPortBeforeSending() throws Exception {
        final long own = Listener.ownUid(Path.of("/proc/self/status"));
        final Path tcp = dir.resolve("tcp");
        Files.write(tcp, List.of(HEAD, listening(8008, own + 1)), StandardCharsets.US_ASCII);
        final MatrixClient client =
                new MatrixClient(
                        new Config(URI.create("http://a.localhost:8008"), "syt_token"),
                        List.of(tcp));

        assertThatThrownBy(() -> client.get(RawAsk.get("/_matrix/client/v3/account/whoami")))
                .as("another account must receive no token on a localhost subdomain")
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode())
                                    .as("the listener's owner is refused before connecting")
                                    .isEqualTo(Exit.CONFIG);
                            assertThat(failure)
                                    .as("the token was withheld")
                                    .hasMessageContaining("no token goes to it");
                        });
    }

    @Test
    @DisplayName(
            "Every request asks again whose the port is: another uid there by then gets nothing")
    void everyRequestAsksAgain() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final URI url = URI.create(homeserver.url());
            final long own = Listener.ownUid(Path.of("/proc/self/status"));
            final Path tcp = dir.resolve("tcp");
            Files.write(
                    tcp, List.of(HEAD, listening(url.getPort(), own)), StandardCharsets.US_ASCII);
            final MatrixClient client =
                    new MatrixClient(new Config(url, "syt_token"), List.of(tcp));
            homeserver.answer(200, "{\"user_id\":\"@bob:matrix.test\"}");
            client.get(RawAsk.get("/_matrix/client/v3/account/whoami"));

            Files.write(
                    tcp,
                    List.of(HEAD, listening(url.getPort(), own + 1)),
                    StandardCharsets.US_ASCII);

            assertThatThrownBy(() -> client.get(RawAsk.get("/_matrix/client/v3/account/whoami")))
                    .as("the second request, once another uid holds the port")
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure ->
                                    assertThat(failure.exitCode())
                                            .as("refused as configuration")
                                            .isEqualTo(Exit.CONFIG));
            assertThat(homeserver.requests()).as("only the first request went out").hasSize(1);
        }
    }

    /** A person's client port is held by the system manager, so uid 0 listens there. */
    @Test
    void theCallersOwnClientPortHeldByRootSendsTheRequest() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"ok\":true}");
            final int port = URI.create(homeserver.url()).getPort();
            final ClientPort anns =
                    ClientPortTest.dropIn(
                            dir.resolve("units"), "ann", "ListenStream=127.0.0.1:" + port);

            assertThat(
                            heldByRoot(port, anns)
                                    .get(RawAsk.get("/_matrix/test"))
                                    .path("ok")
                                    .asBoolean())
                    .as("the gate answers on the caller's own client port")
                    .isTrue();
            assertThat(homeserver.requests()).as("one request arrived").hasSize(1);
        }
    }

    /** The proxy behind the port runs as its person, who would hold the other's token. */
    @Test
    void anotherAccountNamingAPersonsClientPortSendsNothing() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"ok\":true}");
            final int port = URI.create(homeserver.url()).getPort();
            final Path units = dir.resolve("units");
            ClientPortTest.dropIn(units, "ann", "ListenStream=127.0.0.1:" + port);
            final MatrixClient bobs = heldByRoot(port, ClientPortTest.of(units, "bob"));

            assertThatThrownBy(() -> bobs.get(RawAsk.get("/_matrix/test")))
                    .as("bob naming ann's client port")
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure ->
                                    assertThat(failure.exitCode())
                                            .as("refused as configuration")
                                            .isEqualTo(Exit.CONFIG))
                    .hasMessageContaining("no token goes to it");
            assertThat(homeserver.requests()).as("nothing reached ann's proxy").isEmpty();
        }
    }

    /** Harm guarded: the gate refuses each request on a client port, so nobody gets through it. */
    @Test
    void aRequestOnAClientPortIsOneTheGateReads() throws Exception {
        try (ServerSocket gate = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                ExecutorService executor = Executors.newSingleThreadExecutor()) {
            gate.setSoTimeout(10_000);
            final Future<GateRequest> read =
                    executor.submit(
                            () -> {
                                try (Socket connection = gate.accept()) {
                                    final GateRequest request =
                                            GateRequest.read(connection.getInputStream());
                                    connection
                                            .getOutputStream()
                                            .write(
                                                    "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}"
                                                            .getBytes(StandardCharsets.US_ASCII));
                                    return request;
                                }
                            });
            final ClientPort anns =
                    ClientPortTest.dropIn(
                            dir.resolve("units"),
                            "ann",
                            "ListenStream=127.0.0.1:" + gate.getLocalPort());

            heldByRoot(gate.getLocalPort(), anns).get(RawAsk.get("/_matrix/test"));

            assertThat(read.get(10, TimeUnit.SECONDS))
                    .as("the request as the gate reads it")
                    .isNotNull();
        }
    }

    private MatrixClient heldByRoot(final int port, final ClientPort clientPort) throws Exception {
        final Path tcp = dir.resolve("tcp");
        Files.write(tcp, List.of(HEAD, listening(port, 0)), StandardCharsets.US_ASCII);
        return new MatrixClient(
                new Config(URI.create("http://gate.localhost:" + port), "syt_token"),
                List.of(tcp),
                clientPort);
    }
}
