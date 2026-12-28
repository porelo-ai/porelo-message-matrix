package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The gate's own connections to the homeserver's private socket. */
@Timeout(20)
class GateHomeserverTest {

    @TempDir private Path dir;
    private Map<String, String> env;

    @BeforeEach
    void prepare() throws Exception {
        env = Map.of("XDG_RUNTIME_DIR", dir.toString());
        GateFiles.privateDirectory(GateFiles.runtime(env));
    }

    /** One listening where the homeserver's unit has it listen. */
    private FakeSocketHomeserver homeserver(final String answer) throws Exception {
        return homeserver(answer, false, Duration.ZERO);
    }

    private FakeSocketHomeserver homeserver(
            final String answer, final boolean keepOpen, final Duration after) throws Exception {
        final Path socket = GateFiles.runtime(env).resolve("homeserver.sock");
        final var homeserver = new FakeSocketHomeserver(socket, answer, keepOpen, after);
        Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"));
        return homeserver;
    }

    /** Harm guarded: while the homeserver is down, the gate's log names a path and no reason. */
    @Test
    void aMissingSocketIsSaidSo() {
        assertThatThrownBy(() -> new GateHomeserver(env).client(""))
                .hasMessageContaining("the homeserver's socket is not there");
    }

    private GateHomeserver impatient() {
        return new GateHomeserver(env, Duration.ofSeconds(5), Duration.ofMillis(300));
    }

    /** Harm guarded: a homeserver that hangs holds every sign-in, and the gate with it. */
    @Test
    void aPasswordLoginNobodyAnswersEnds() throws Exception {
        try (var homeserver = homeserver("", true, Duration.ZERO)) {
            assertThatThrownBy(
                            () ->
                                    impatient()
                                            .passwordLogin(
                                                    request(
                                                            "POST",
                                                            "/_matrix/client/v3/login",
                                                            "{}")))
                    .isInstanceOf(HttpTimeoutException.class);
        }
    }

    /** Harm guarded: a request passed on to a homeserver that hangs never ends. */
    @Test
    void aForwardedRequestNobodyAnswersEnds() throws Exception {
        final var out = new ByteArrayOutputStream();
        try (var homeserver = homeserver("", true, Duration.ZERO)) {
            assertThatThrownBy(
                            () ->
                                    impatient()
                                            .forward(
                                                    request("GET", "/_matrix/client/versions", ""),
                                                    out))
                    .isInstanceOf(HttpTimeoutException.class);
        }
        assertThat(out.size()).as("bytes the client got").isZero();
    }

    /** Harm guarded: a body the homeserver never takes holds the gate's thread for good. */
    @Test
    void aBodyNobodyReadsEnds() throws Exception {
        final Path socket = GateFiles.runtime(env).resolve("homeserver.sock");
        try (var deaf = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            deaf.bind(UnixDomainSocketAddress.of(socket));
            Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"));
            assertThatThrownBy(
                            () ->
                                    impatient()
                                            .forward(
                                                    request(
                                                            "PUT",
                                                            "/_matrix/client/v3/x",
                                                            "a".repeat(900_000)),
                                                    new ByteArrayOutputStream()))
                    .isInstanceOf(HttpTimeoutException.class);
        }
    }

    /** Harm guarded: every quiet sync of a person's client is cut off, and messages come late. */
    @Test
    void aSyncHeldLongerThanTheLimitArrivesWhole() throws Exception {
        final String answer = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}";
        final var out = new ByteArrayOutputStream();
        try (var homeserver = homeserver(answer, false, Duration.ofMillis(900))) {
            assertThat(
                            impatient()
                                    .forward(
                                            request(
                                                    "GET",
                                                    "/_matrix/client/v3/sync?timeout=2000",
                                                    ""),
                                            out))
                    .isEqualTo(new GateService.Passed(200, ""));
        }
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo(answer);
    }

    /** Harm guarded: a client has the gate wait minutes for what no homeserver holds back. */
    @Test
    void onlyASyncIsGivenTheTimeItAsksFor() throws Exception {
        try (var homeserver = homeserver("", true, Duration.ZERO)) {
            final long started = System.nanoTime();
            assertThatThrownBy(
                            () ->
                                    impatient()
                                            .forward(
                                                    request(
                                                            "GET",
                                                            "/_matrix/client/versions?timeout=5000",
                                                            ""),
                                                    new ByteArrayOutputStream()))
                    .isInstanceOf(HttpTimeoutException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - started))
                    .isLessThan(Duration.ofSeconds(4));
        }
    }

    /** Harm guarded: an answer that stops halfway is held open for good, or told as whole. */
    @Test
    void anAnswerThatStopsHalfwayIsToldAsBrokenOff() throws Exception {
        final String part = "HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\n{";
        final var out = new ByteArrayOutputStream();
        try (var homeserver = homeserver(part, true, Duration.ZERO)) {
            assertThatThrownBy(
                            () ->
                                    impatient()
                                            .forward(
                                                    request("GET", "/_matrix/client/versions", ""),
                                                    out))
                    .isInstanceOfSatisfying(
                            GateService.BrokenOff.class,
                            ex -> assertThat(ex.status()).isEqualTo(200));
        }
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo(part);
    }

    private static GateRequest request(final String method, final String path, final String body)
            throws Exception {
        final String wire =
                method
                        + " "
                        + path
                        + " HTTP/1.1\r\nHost: localhost\r\nContent-Length: "
                        + body.length()
                        + "\r\n\r\n"
                        + body;
        return Objects.requireNonNull(
                GateRequest.read(new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8))));
    }

    /** Harm guarded: a refusal passed on is changed, or the log does not say which it was. */
    @Test
    void aRefusalPassedOnArrivesUnchangedAndNamesItsErrcode() throws Exception {
        final String body = "{\"errcode\":\"M_LIMIT_EXCEEDED\",\"error\":\"slow down\"}";
        final String answer =
                "HTTP/1.1 429 Too Many Requests\r\nContent-Length: "
                        + body.length()
                        + "\r\nRetry-After: 2\r\n\r\n"
                        + body;
        final var out = new ByteArrayOutputStream();
        try (var homeserver = homeserver(answer)) {
            assertThat(
                            new GateHomeserver(env)
                                    .forward(request("GET", "/_matrix/client/v3/sync", ""), out))
                    .isEqualTo(new GateService.Passed(429, "M_LIMIT_EXCEEDED"));
        }
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo(answer);
    }

    /** Harm guarded: a person's password, echoed by the homeserver, stands in the gate's log. */
    @Test
    void aRefusedPasswordLoginKeepsTheHomeserversWordsWithoutThePassword() throws Exception {
        final String body = "{\"errcode\":\"M_FORBIDDEN\",\"error\":\"not hidden-word\"}";
        try (var homeserver =
                homeserver(
                        "HTTP/1.1 403 Forbidden\r\nRetry-After: 2\r\nContent-Length: "
                                + body.length()
                                + "\r\n\r\n"
                                + body)) {
            final GateResponse refused =
                    new GateHomeserver(env)
                            .passwordLogin(
                                    request(
                                            "POST",
                                            "/_matrix/client/v3/login",
                                            "{\"password\":\"hidden-word\"}"));
            assertThat(refused.refusal()).isEqualTo("403 M_FORBIDDEN: not ***, to wait 2 s");
            assertThat(refused.reason()).isEqualTo("M_FORBIDDEN");
        }
    }

    /** Harm guarded: a password echoed as the errcode stands in the gate's log. */
    @Test
    void aSecretEchoedAsTheErrcodeIsNoReason() throws Exception {
        final String body = "{\"errcode\":\"TOPSECRET\"}";
        final String answer =
                "HTTP/1.1 403 Forbidden\r\nContent-Length: " + body.length() + "\r\n\r\n" + body;
        final GateRequest login =
                request("POST", "/_matrix/client/v3/login", "{\"password\":\"TOPSECRET\"}");
        try (var homeserver = homeserver(answer)) {
            final GateResponse refused = new GateHomeserver(env).passwordLogin(login);
            assertThat(refused.reason() + refused.refusal()).doesNotContain("TOPSECRET");
        }
        try (var homeserver = homeserver(answer)) {
            assertThat(new GateHomeserver(env).forward(login, new ByteArrayOutputStream()))
                    .isEqualTo(new GateService.Passed(403, ""));
        }
    }
}
