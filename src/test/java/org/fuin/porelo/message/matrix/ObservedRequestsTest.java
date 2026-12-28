package org.fuin.porelo.message.matrix;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm guarded: whoever reads a host's telemetry reads a token, a room or a person's words in it,
 * or a request goes unseen.
 */
@Timeout(20)
class ObservedRequestsTest {

    private static final String OK = "HTTP/1.1 200 OK\r\nContent-Length: 11\r\n\r\n{\"ok\":true}";

    private static final String WHOAMI = "matrix GET /_matrix/client/v3/account/whoami at ";

    private static final String SEND =
            "matrix PUT /_matrix/client/v3/rooms/{roomId}/send/{eventType}/{txnId} at ";

    @TempDir private Path dir;

    private final RecordingObserver observer = new RecordingObserver();

    @AfterEach
    void nobodyIsToldAnyMore() {
        Observation.use(org.fuin.porelo.forge.http.HttpObserver.NONE);
    }

    private MatrixClient client(final String url, final String token) throws Failure {
        return client(url, token, observer);
    }

    private static MatrixClient client(
            final String url, final String token, final RecordingObserver observer) throws Failure {
        return new MatrixClient(
                new Config(URI.create(url), token), Listener.TABLES, null, observer);
    }

    private Path socket() {
        return dir.resolve("hs.sock");
    }

    @Test
    void aRequestOverTcpIsToldByItsRouteStatusAndBytes() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"user_id\":\"@relay:x\"}")
                    .answer(200, "{\"event_id\":\"$1\"}");
            final String at = URI.create(homeserver.url()).getAuthority();
            Observation.use(observer);

            new CheckService(homeserver.client("t")).check();
            homeserver
                    .client("t")
                    .put(
                            Ask.of(MatrixRoutes.SEND, "!r:x", "m.room.message", "txn"),
                            MatrixClient.JSON.createObjectNode().put("body", "hi"));

            assertThat(observer.requests())
                    .as("one exchange for each request, closed once its answer was read")
                    .containsExactly(
                            WHOAMI + at + " status=200 sent=0 got=22 closed",
                            SEND + at + " status=200 sent=13 got=17 closed");
        }
    }

    @Test
    void aRequestOverASocketIsToldWithoutThePathOfTheSocket() throws Exception {
        try (FakeSocketHomeserver server = new FakeSocketHomeserver(socket(), OK)) {
            client("unix:" + socket(), "t")
                    .put(
                            Ask.of(MatrixRoutes.SEND, "!r:x", "m.room.message", "txn"),
                            MatrixClient.JSON.createObjectNode().put("body", "hi"));

            assertThat(server.request()).as("the request itself").startsWith("PUT /_matrix/");
            assertThat(observer.requests())
                    .as("localhost and no port, whatever the socket's path")
                    .containsExactly(SEND + "localhost:-1 status=200 sent=13 got=11 closed");
        }
    }

    @Test
    void nothingOfOneRequestIsTold() throws Exception {
        final List<String> planted =
                List.of(
                        "planted-token",
                        "planted-room",
                        "planted-user",
                        "planted-alias",
                        "planted-event",
                        "planted-txn",
                        "planted-query",
                        "planted-body",
                        "planted-answer",
                        "planted-error",
                        dir.getFileName().toString());
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"room_id\":\"planted-answer\"}")
                    .answer(200, "{}")
                    .answer(200, "{}")
                    .answer(200, "{}")
                    .answer(403, "{\"errcode\":\"M_FORBIDDEN\",\"error\":\"planted-error\"}");
            final MatrixClient tcp = client(homeserver.url(), "planted-token");
            final Ask send =
                    Ask.of(MatrixRoutes.SEND, "!planted-room:x", "m.room.message", "planted-txn");
            final var body = MatrixClient.JSON.createObjectNode().put("body", "planted-body");
            tcp.get(Ask.of(MatrixRoutes.ROOM_OF_ALIAS, "#planted-alias:x"));
            tcp.get(Ask.of(MatrixRoutes.EVENT, "!planted-room:x", "$planted-event"));
            tcp.get(
                    Ask.of(
                            MatrixRoutes.STATE_OF,
                            "!planted-room:x",
                            "m.room.member",
                            "@planted-user:x"));
            tcp.get(Ask.of(MatrixRoutes.SYNC).with("since", "planted-query"));
            assertThatThrownBy(() -> tcp.put(send, body))
                    .as("a refusal")
                    .hasMessageContaining("planted-error");
            try (FakeSocketHomeserver server = new FakeSocketHomeserver(socket(), OK)) {
                client("unix:" + socket(), "planted-token").put(send, body);
                assertThat(server.request())
                        .as("what the search must not find is in the request itself")
                        .contains("planted-token", "planted-room", "planted-txn", "planted-body");
            }
            final MatrixClient gone = client("unix:" + dir.resolve("gone.sock"), "planted-token");
            assertThatThrownBy(() -> gone.put(send, body))
                    .as("no answer")
                    .isInstanceOf(Failure.class);

            assertThat(observer.requests())
                    .as("the requests told, the last one four times")
                    .hasSize(10);
            assertThat(String.join("\n", observer.requests()))
                    .as("everything the observer was told")
                    .doesNotContain(planted);
        }
        assertThat(
                        Ask.of(MatrixRoutes.EVENT, "!planted-room:x", "$planted-event")
                                .with("q", "planted-query"))
                .as("a request written into a message or a log")
                .asString()
                .doesNotContain("planted");
    }

    @Test
    void aFailureOnTheSocketIsToldByAFixedWord() throws Exception {
        final Path gone = dir.resolve("gone.sock");
        assertThatThrownBy(
                        () ->
                                client("unix:" + gone, "t")
                                        .rawExchange(Ask.of(MatrixRoutes.WHOAMI), null))
                .isInstanceOf(Failure.class);
        try (FakeSocketHomeserver ignored =
                new FakeSocketHomeserver(
                        socket(), "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{", true)) {
            final HttpRequest.Builder request =
                    HttpRequest.newBuilder(URI.create("http://localhost/"))
                            .timeout(Duration.ofMillis(100));
            final SocketWire wire =
                    new SocketWire(socket(), Duration.ofSeconds(10), null, observer);
            assertThatThrownBy(() -> wire.send(MatrixRoutes.WHOAMI, request))
                    .isInstanceOf(java.io.IOException.class);
        }
        try (FakeSocketHomeserver ignored = new FakeSocketHomeserver(socket(), OK)) {
            final UserPrincipal somebodyElse = () -> "somebody-else";
            final MatrixClient client =
                    new MatrixClient(
                            new Config(URI.create("unix:" + socket()), "t"),
                            Listener.TABLES,
                            somebodyElse,
                            observer);
            assertThatThrownBy(() -> client.get(Ask.of(MatrixRoutes.WHOAMI)))
                    .isInstanceOf(Failure.class);
        }
        assertThat(observer.requests())
                .as("no connection, no end of the answer, another account's listener")
                .containsExactly(
                        WHOAMI + "localhost:-1 failed=connect closed",
                        WHOAMI + "localhost:-1 failed=timeout closed",
                        WHOAMI + "localhost:-1 failed=foreign_listener closed");
    }

    @Test
    void theTraceIsSentOverTheSocket() throws Exception {
        final String parent = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";
        try (FakeSocketHomeserver server = new FakeSocketHomeserver(socket(), OK)) {
            client("unix:" + socket(), "t", new RecordingObserver(Map.of("traceparent", parent)))
                    .get(Ask.of(MatrixRoutes.WHOAMI));
            assertThat(server.request())
                    .as("the request's headers")
                    .containsOnlyOnce("traceparent: " + parent + "\r\n");
        }
    }

    /** Harm guarded: a caller's environment writes headers of its own beside the token. */
    @Test
    void aTraceWithALineBreakIsNeverWritten() throws Exception {
        final RecordingObserver broken =
                new RecordingObserver(Map.of("traceparent", "00-1\r\nX-Planted: yes"));
        try (FakeSocketHomeserver server = new FakeSocketHomeserver(socket(), OK)) {
            client("unix:" + socket(), "t", broken).get(Ask.of(MatrixRoutes.WHOAMI));
            assertThat(server.request())
                    .as("the request goes without the trace")
                    .startsWith("GET ")
                    .doesNotContain("X-Planted", "traceparent");
        }
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{}");
            Observation.use(broken);
            ReadinessProbe.awaitUp(
                    URI.create(homeserver.url()),
                    Duration.ofSeconds(5),
                    new PrintStream(java.io.OutputStream.nullOutputStream()));
            assertThat(homeserver.requests()).as("the probe's one try").hasSize(1);
        }
    }

    @Test
    void theWaitForAStartingHomeserverIsOneRequest() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(503, "{}").answer(503, "{}").answer(200, "{}");
            final int port = URI.create(homeserver.url()).getPort();
            Observation.use(observer);
            ReadinessProbe.awaitUp(
                    URI.create("http://matrix.localhost:" + port),
                    Duration.ofSeconds(10),
                    new PrintStream(java.io.OutputStream.nullOutputStream()));
            assertThat(homeserver.requests()).as("the tries").hasSize(3);
            assertThat(observer.requests())
                    .as("the whole wait, at the address and not at the name")
                    .containsExactly(
                            "matrix GET /_matrix/client/versions at 127.0.0.1:"
                                    + port
                                    + " status=200 sent=0 got=0 closed");
        }
    }

    @Test
    void anArgumentThatNamesNothingIsNotSent() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final MatrixClient client = client(homeserver.url(), "t");
            for (final String nothing : List.of("", ".", "..")) {
                assertThat(client.find(Ask.of(MatrixRoutes.EVENT, "!r:x", nothing)))
                        .as("an event '%s' is not there", nothing)
                        .isNull();
                assertThatThrownBy(() -> client.get(Ask.of(MatrixRoutes.EVENT, "!r:x", nothing)))
                        .as("asked for as one that must be there: '%s'", nothing)
                        .isInstanceOfSatisfying(
                                Failure.class,
                                failure ->
                                        assertThat(failure.exitCode())
                                                .as("the exit code")
                                                .isEqualTo(Exit.PROTOCOL));
            }
            assertThat(homeserver.requests()).as("requests sent").isEmpty();
            assertThat(observer.requests()).as("requests told").isEmpty();
        }
    }

    /** The addresses stay those of the time a path was written by hand. */
    @Test
    void anArgumentIsEncodedAndTheQueryFollows() throws Exception {
        assertThat(
                        Ask.of(MatrixRoutes.CONTEXT, "!a/b:x", "$e f+1")
                                .with("limit", "0")
                                .with("filter", "{\"a\":\"b c\"}")
                                .address())
                .as("the address")
                .isEqualTo(
                        "/_matrix/client/v3/rooms/%21a%2Fb%3Ax/context/%24e%20f%2B1"
                                + "?limit=0&filter=%7B%22a%22%3A%22b%20c%22%7D");
    }

    @Test
    void onlyTheClientAndTheProbeSendThroughTheJdk() {
        final var classes =
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages("org.fuin.porelo.message.matrix");
        assertThat(classes.get(MatrixClient.class).getDirectDependenciesFromSelf())
                .as("the search finds a known use")
                .anyMatch(use -> use.getTargetClass().isEquivalentTo(HttpClient.class));
        noClasses()
                .that()
                .haveNameNotMatching(
                        Pattern.quote(MatrixClient.class.getName())
                                + ".*|"
                                + Pattern.quote(ReadinessProbe.class.getName())
                                + ".*")
                .should()
                .dependOnClassesThat()
                .areAssignableTo(HttpClient.class)
                .because("a request sent past them is told to nobody")
                .check(classes);
    }
}
