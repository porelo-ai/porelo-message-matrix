package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The gate's connection: reading each request, mapping it for the service, writing the answer and
 * the refusal log, and closing. What the service decides is {@link GateServiceTest}'s.
 */
class GateTest {
    @TempDir private Path dir;
    private final Map<String, String> env = new HashMap<>();
    private final List<String> calls = new ArrayList<>();
    private final ByteArrayOutputStream log = new ByteArrayOutputStream();
    private Path group;
    private String identity = "@alice:example.org";
    private Gate gate;
    private final String adminToken = Accounts.secret();
    private int forwardStatus = 200;
    private String lastAnswer = "";
    private @Nullable Failure unreachable;
    private GateService.@Nullable BrokenOff brokenOff;

    @BeforeEach
    void prepare() throws Exception {
        env.put("XDG_CONFIG_HOME", dir.resolve("config").toString());
        env.put(
                MatrixFeature.LOCK_VARIABLE,
                Files.createFile(dir.resolve("matrix.lock")).toString());
        group = Files.writeString(dir.resolve("group"), "porelo-people:x:101:alice\n");
        GateFiles.privateDirectory(GateFiles.directory(env));
        GateFiles.write(GateFiles.directory(env).resolve("admin-token"), adminToken, false);
        Files.writeString(
                HomeserverConf.directory(env).resolve("homeserver.conf"),
                "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8009\n");
        gate =
                new Gate(
                        "alice",
                        env,
                        group,
                        new GateService.Backend() {
                            @Override
                            public GateResponse exchange(
                                    final String token,
                                    final Ask ask,
                                    final @Nullable JsonNode body)
                                    throws Failure {
                                final String path = address(ask);
                                if (unreachable != null) {
                                    throw unreachable;
                                }

                                calls.add(path);
                                if (path.endsWith("whoami")) {
                                    return new GateResponse(
                                            200,
                                            MatrixClient.JSON
                                                    .createObjectNode()
                                                    .put(
                                                            "user_id",
                                                            token.equals(adminToken)
                                                                    ? "@porelo:example.org"
                                                                    : identity)
                                                    .put("device_id", "device"));
                                }
                                return new GateResponse(
                                        200,
                                        MatrixClient.JSON
                                                .createObjectNode()
                                                .put("available", true));
                            }

                            @Override
                            public GateResponse passwordLogin(final GateRequest request) {
                                calls.add(request.path());
                                return new GateResponse(200, MatrixClient.JSON.createObjectNode());
                            }

                            @Override
                            public GateService.Passed forward(
                                    final GateRequest request, final OutputStream out)
                                    throws java.io.IOException {
                                calls.add(request.path());
                                if (brokenOff != null) {
                                    throw brokenOff;
                                }
                                new GateResponse(
                                                forwardStatus, MatrixClient.JSON.createObjectNode())
                                        .write(out, false);
                                return new GateService.Passed(
                                        forwardStatus,
                                        forwardStatus < 400 ? "" : "M_LIMIT_EXCEEDED");
                            }

                            @Override
                            public MatrixClient client(final String token) throws Failure {
                                return new MatrixClient(
                                        new Config(
                                                java.net.URI.create("http://127.0.0.1:1"), token));
                            }

                            @Override
                            public void hold() {
                                calls.add("hold");
                            }
                        },
                        new PrintStream(log, true, StandardCharsets.UTF_8));
    }

    private int request(
            final String method, final String path, final String token, final String body)
            throws Exception {
        return request(method, path, token, body, "localhost");
    }

    private int request(
            final String method,
            final String path,
            final String token,
            final String body,
            final String host)
            throws Exception {
        return request(method, path, token, body, host, "");
    }

    private int request(
            final String method,
            final String path,
            final String token,
            final String body,
            final String host,
            final String headers)
            throws Exception {
        final var out = new ByteArrayOutputStream();
        gate.serve(
                new ByteArrayInputStream(
                        wire(method, path, token, body, host, headers)
                                .getBytes(StandardCharsets.UTF_8)),
                out);
        lastAnswer = out.toString(StandardCharsets.UTF_8);
        return Integer.parseInt(lastAnswer.substring(9, 12));
    }

    private static String wire(
            final String method,
            final String path,
            final String token,
            final String body,
            final String host,
            final String headers) {
        return method
                + " "
                + path
                + " HTTP/1.1\r\nHost: "
                + host
                + "\r\n"
                + headers
                + (token.isEmpty() ? "" : "Authorization: Bearer " + token + "\r\n")
                + "Content-Length: "
                + body.getBytes(StandardCharsets.UTF_8).length
                + "\r\n\r\n"
                + body;
    }

    /** Harm guarded: the service decides on a request other than the one the client sent. */
    @Test
    void aRequestIsMappedWithEveryPartTheServiceDecidesOn() throws Exception {
        final String token = Accounts.secret();
        final GateRequest read =
                Objects.requireNonNull(
                        GateRequest.read(
                                new ByteArrayInputStream(
                                        wire(
                                                        "GET",
                                                        "/_matrix/client/v3/login/sso/redirect"
                                                                + "?redirectUrl=element%3A%2F%2Fx"
                                                                + "&username=alice",
                                                        token,
                                                        "{}",
                                                        "walk.localhost:8448",
                                                        "Origin: vector://vector\r\n"
                                                                + "Sec-Fetch-Site: none\r\n")
                                                .getBytes(StandardCharsets.UTF_8))));
        final GateService.Request request = Gate.request(read);
        assertThat(request.method()).isEqualTo("GET");
        assertThat(request.path()).isEqualTo("/_matrix/client/v3/login/sso/redirect");
        assertThat(request.host()).isEqualTo("walk.localhost:8448");
        assertThat(request.origin()).isEqualTo("vector://vector");
        assertThat(request.fetchSite()).isEqualTo("none");
        assertThat(request.token()).isEqualTo(token);
        assertThat(request.username()).isEqualTo("alice");
        assertThat(request.redirectUrl()).isEqualTo("element://x");
        assertThat(new String(request.body(), StandardCharsets.UTF_8)).isEqualTo("{}");
        assertThat(request.wire()).as("the request forwarded is the one read").isSameAs(read);
    }

    /** Harm guarded: refusal logs disclose passwords or bearer tokens. */
    @Test
    void refusalLogsContainOnlyTheCallerMethodPathAndStatus() throws Exception {
        final String secret = Accounts.secret();
        identity = "@bob:example.org";
        request("GET", "/_matrix/client/v3/sync?access_token=" + secret, "", "");
        assertThat(log.toString(StandardCharsets.UTF_8))
                .as("one redacted refusal")
                .isEqualTo("alice GET /_matrix/client/v3/sync 403\n");
    }

    /**
     * Harm guarded: a decoded space in a refused path makes the log line read as another status.
     */
    @Test
    void aDecodedSpaceInARefusedPathCannotShiftTheLogsColumns() throws Exception {
        assertThat(request("GET", "/_matrix/client/v3/sync%20200", "", ""))
                .as("past the parser, and refused for having no token")
                .isEqualTo(401);
        assertThat(log.toString(StandardCharsets.UTF_8))
                .as("the decoded space is masked, so 401 stays the only status")
                .isEqualTo("alice GET /_matrix/client/v3/sync?200 401\n");
    }

    /** Harm guarded: a reserved alias is claimed through an encoded path. */
    @Test
    void anEncodedLetterInAnAliasIsRefusedBeforeAnyCheck() throws Exception {
        assertThat(
                        request(
                                "PUT",
                                "/_matrix/client/v3/directory/room/%23%70orelo-demo%3Aexample.org",
                                Accounts.secret(),
                                "{}"))
                .as("an encoded letter is refused before any check")
                .isEqualTo(400);
        assertThat(calls).as("not even the token is asked about").isEmpty();
    }

    /** Harm guarded: a malformed body leaves a pipelined request active. */
    @Test
    void malformedAliasBodiesAreBadRequestsAndClose() throws Exception {
        assertThat(request("POST", "/_matrix/client/v3/createRoom", Accounts.secret(), "{invalid"))
                .as("malformed JSON")
                .isEqualTo(400);
        assertThat(lastAnswer)
                .as("bad requests close the connection")
                .contains("Connection: close\r\n");
        assertThat(calls)
                .as("no room request was forwarded")
                .containsExactly("/_matrix/client/v3/account/whoami");
    }

    /**
     * Harm guarded: a second request on the connection is read into the homeserver's answer, copied
     * as it came for a connection that ends with it.
     */
    @Test
    void aPassedRequestEndsTheConnection() throws Exception {
        final String one = "GET /_matrix/client/versions HTTP/1.1\r\nHost: localhost\r\n\r\n";
        final var out = new ByteArrayOutputStream();
        gate.serve(new ByteArrayInputStream((one + one).getBytes(StandardCharsets.UTF_8)), out);
        assertThat(calls).as("only the first is passed").hasSize(1);
    }

    /** Harm guarded: Element, a browser client, cannot reach the homeserver it signs in to. */
    @Test
    void elementsPreflightIsAnsweredWithoutAToken() throws Exception {
        assertThat(
                        request(
                                "OPTIONS",
                                "/_matrix/client/v3/sync",
                                "",
                                "",
                                "walk.localhost:8448",
                                "Origin: vector://vector\r\n"
                                        + "Access-Control-Request-Method: GET\r\n"
                                        + "Access-Control-Request-Headers: authorization\r\n"))
                .isEqualTo(204);
        assertThat(lastAnswer)
                .contains("Access-Control-Allow-Origin: vector://vector\r\n")
                .contains("Access-Control-Allow-Headers: ")
                .containsIgnoringCase("authorization")
                .contains("Access-Control-Allow-Methods: ");
        assertThat(calls).as("nothing was sent upstream").isEmpty();
    }

    /** Harm guarded: a browser client refused the gate's own answers for want of CORS headers. */
    @Test
    void theGatesOwnAnswersAllowItsClientsOrigin() throws Exception {
        for (final String origin :
                List.of(
                        "vector://vector",
                        "http://walk.localhost:8448",
                        "http://WALK.localhost:8448")) {
            for (final String path :
                    List.of("/.well-known/matrix/client", "/_matrix/client/v3/login")) {
                assertThat(
                                request(
                                        "GET",
                                        path,
                                        "",
                                        "",
                                        "walk.localhost:8448",
                                        "Origin: " + origin + "\r\n"))
                        .as(path + " from " + origin)
                        .isEqualTo(200);
                assertThat(lastAnswer)
                        .as(path + " from " + origin)
                        .contains("Access-Control-Allow-Origin: " + origin + "\r\n");
            }
        }
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/login",
                                "",
                                "{}",
                                "localhost",
                                "Origin: vector://vector\r\n"))
                .as("a refusal")
                .isEqualTo(400);
        assertThat(lastAnswer).contains("Access-Control-Allow-Origin: vector://vector\r\n");
        request("GET", "/.well-known/matrix/client", "", "");
        assertThat(lastAnswer).as("no origin, no CORS").doesNotContain("Access-Control-");
    }

    /** Harm guarded: a web page in the person's browser reads the gate's login answer. */
    @Test
    void aForeignOriginIsRefused() throws Exception {
        for (final String origin :
                List.of(
                        "https://evil.example",
                        "null",
                        "http://localhost.evil.example",
                        "vector://vector.evil.example",
                        "https://app.element.io")) {
            for (final String method : List.of("OPTIONS", "GET")) {
                assertThat(
                                request(
                                        method,
                                        "/_matrix/client/v3/login",
                                        "",
                                        "",
                                        "localhost",
                                        "Origin: " + origin + "\r\n"))
                        .as(method + " from " + origin)
                        .isEqualTo(403);
                assertThat(lastAnswer).as(origin).doesNotContain("Access-Control-");
            }
        }
        assertThat(calls).as("nothing was sent upstream").isEmpty();
    }

    /**
     * Harm guarded: a script on another local site in the person's browser, such as the forge's web
     * through the same tunnel, reads the gate's answers or registers a name of the person's.
     */
    @Test
    void aPageOnAnotherLocalSiteIsRefused() throws Exception {
        for (final String origin :
                List.of(
                        "http://127.0.0.1:8448",
                        "http://walk.localhost:9999",
                        "http://forge.localhost:8448",
                        "http://localhost:8448",
                        "https://walk.localhost:8448",
                        "http://walk.localhost")) {
            for (final String method : List.of("OPTIONS", "GET")) {
                assertThat(
                                request(
                                        method,
                                        "/_matrix/client/v3/login",
                                        "",
                                        "",
                                        "walk.localhost:8448",
                                        "Origin: " + origin + "\r\n"))
                        .as(method + " from " + origin)
                        .isEqualTo(403);
                assertThat(lastAnswer).as(origin).doesNotContain("Access-Control-");
            }
            assertThat(
                            request(
                                    "POST",
                                    "/_matrix/client/v3/register",
                                    "",
                                    "{\"username\":\"porelo.alice\",\"password\":\"fixture\",\"auth\":{\"type\":\"m.login.dummy\"}}",
                                    "walk.localhost:8448",
                                    "Origin: " + origin + "\r\n"))
                    .as("a registration from " + origin)
                    .isEqualTo(403);
            assertThat(lastAnswer).as(origin).doesNotContain("access_token");
        }
        assertThat(calls).as("nothing was sent upstream").isEmpty();
    }

    private String registration(final String username) {
        return MatrixClient.JSON
                .createObjectNode()
                .put("username", username)
                .put("password", "fixture")
                .set("auth", MatrixClient.JSON.createObjectNode().put("type", "m.login.dummy"))
                .toString();
    }

    private int register(final String body) throws Exception {
        return request("POST", "/_matrix/client/v3/register", "", body);
    }

    /** Harm guarded: a request after a refusal reads as part of the one before it. */
    @Test
    void aBadRequestsAnswerEndsTheConnection() throws Exception {
        final String body = "{\"username\":\"bob\"}";
        final String refused =
                "POST /_matrix/client/v3/register HTTP/1.1\r\nHost: localhost\r\n"
                        + "Content-Length: "
                        + body.length()
                        + "\r\n\r\n"
                        + body;
        final String next = "GET /_matrix/client/versions HTTP/1.1\r\nHost: localhost\r\n\r\n";
        final var out = new ByteArrayOutputStream();
        gate.serve(
                new ByteArrayInputStream((refused + next).getBytes(StandardCharsets.UTF_8)), out);
        assertThat(out.toString(StandardCharsets.UTF_8))
                .as("the answer says the connection ends")
                .contains("Connection: close");
        assertThat(calls).as("the next request is not read").isEmpty();
    }

    /** Harm guarded: a failure nobody sees, as the log is the only trace of a refusal. */
    @Test
    void everyRefusalAndFailureIsLoggedAndNothingElse() throws Exception {
        assertThat(request("GET", "/_matrix/client/versions", "", "")).isEqualTo(200);
        assertThat(log.toString(StandardCharsets.UTF_8)).as("a success is not logged").isEmpty();
        forwardStatus = 400;
        assertThat(request("GET", "/_matrix/client/versions", "", "")).isEqualTo(400);
        assertThat(log.toString(StandardCharsets.UTF_8))
                .as("a homeserver's refusal")
                .isEqualTo("alice GET /_matrix/client/versions 400 M_LIMIT_EXCEEDED\n");
        log.reset();
        assertThat(register("{\"username\":\"bob\"}")).isEqualTo(400);
        assertThat(log.toString(StandardCharsets.UTF_8))
                .as("the gate's own refusal")
                .isEqualTo("alice POST /_matrix/client/v3/register 400\n");
        log.reset();
        final var out = new ByteArrayOutputStream();
        gate.serve(
                new ByteArrayInputStream("no request\r\n\r\n".getBytes(StandardCharsets.UTF_8)),
                out);
        assertThat(log.toString(StandardCharsets.UTF_8))
                .as("a request that cannot be read")
                .isEqualTo("alice - - 400\n");
        log.reset();
        GateFiles.write(GateFiles.directory(env).resolve("admin-token"), Accounts.secret(), true);
        assertThat(register(registration("alice"))).as("a failure inside the gate").isEqualTo(502);
        assertThat(log.toString(StandardCharsets.UTF_8))
                .as("its reason, and nothing of the request")
                .startsWith("alice POST /_matrix/client/v3/register 502 the gate token is not")
                .hasLineCount(1)
                .doesNotContain("fixture");
    }

    /** Harm guarded: a connection ends unasked, or stays open against what the client asked. */
    @Test
    void anAnswerByTheGateEndsTheConnectionOnlyWhenAsked() throws Exception {
        final String body = "{\"username\":\"alice\"}";
        final String request =
                "POST /_matrix/client/v3/register HTTP/1.1\r\nHost: localhost\r\n%s"
                        + "Content-Length: "
                        + body.length()
                        + "\r\n\r\n"
                        + body;
        final var kept = new ByteArrayOutputStream();
        gate.serve(
                new ByteArrayInputStream(
                        (request.formatted("") + request.formatted(""))
                                .getBytes(StandardCharsets.UTF_8)),
                kept);
        assertThat(kept.toString(StandardCharsets.UTF_8))
                .as("both are answered, on a connection left open")
                .doesNotContain("Connection: close")
                .containsSubsequence("HTTP/1.1 401", "HTTP/1.1 401");
        final var ended = new ByteArrayOutputStream();
        final String closing = request.formatted("Connection: close\r\n");
        gate.serve(
                new ByteArrayInputStream(
                        (closing + request.formatted("")).getBytes(StandardCharsets.UTF_8)),
                ended);
        assertThat(ended.toString(StandardCharsets.UTF_8))
                .as("only the first is answered")
                .contains("Connection: close")
                .containsOnlyOnce("HTTP/1.1 401");
    }

    private static final String WHOLE =
            "POST /_matrix/client/v3/register HTTP/1.1\r\nHost: localhost\r\n"
                    + "Content-Length: 20\r\n\r\n{\"username\":\"alice\"}";

    /** Both ends of a connection, with the gate serving one in a thread of its own. */
    private final class Served implements AutoCloseable {

        final Socket client;

        final java.util.concurrent.atomic.AtomicReference<@Nullable Throwable> failed =
                new java.util.concurrent.atomic.AtomicReference<>();

        private final Socket side;

        private final Thread serving;

        Served(final java.time.Duration limit) throws IOException {
            this(limit, "", new java.util.concurrent.CountDownLatch(0));
        }

        /**
         * @param first what the client has said before the gate starts reading, so that the limit
         *     cannot run out before it is said
         * @param hold what the closing of the connection waits for after the socket is closed, so
         *     that the watch is still alive while the gate sees the close
         */
        Served(
                final java.time.Duration limit,
                final String first,
                final java.util.concurrent.CountDownLatch hold)
                throws IOException {
            try (ServerSocket listening =
                    new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
                client =
                        new Socket(
                                java.net.InetAddress.getLoopbackAddress(),
                                listening.getLocalPort());
                side = listening.accept();
            }
            client.setSoTimeout(15_000);
            say(first);
            serving =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try {
                                            gate.serve(
                                                    side.getInputStream(),
                                                    side.getOutputStream(),
                                                    () -> {
                                                        side.close();
                                                        await(hold);
                                                    },
                                                    limit);
                                        } catch (final IOException | RuntimeException ex) {
                                            failed.set(ex);
                                        }
                                    });
        }

        private static void await(final java.util.concurrent.CountDownLatch hold) {
            try {
                hold.await(15, java.util.concurrent.TimeUnit.SECONDS);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

        void say(final String wire) throws IOException {
            client.getOutputStream().write(wire.getBytes(StandardCharsets.UTF_8));
            client.getOutputStream().flush();
        }

        /** One whole answer: its head, and the body that head says follows. */
        String answer() throws IOException {
            final var in = served();
            final var head = new StringBuilder();
            while (head.indexOf("\r\n\r\n") < 0) {
                final int b = in.read();
                if (b < 0) {
                    throw new java.io.EOFException("the connection ended after: " + head);
                }
                head.append((char) b);
            }
            final var length =
                    java.util.regex.Pattern.compile("(?i)content-length: *([0-9]+)").matcher(head);
            if (length.find()) {
                in.readNBytes(Integer.parseInt(length.group(1)));
            }
            return head.toString();
        }

        private java.io.InputStream served() throws IOException {
            return client.getInputStream();
        }

        boolean ended() throws InterruptedException {
            return serving.join(java.time.Duration.ofSeconds(15));
        }

        @Override
        public void close() throws IOException {
            client.close();
            try {
                if (!ended()) {
                    throw new IOException("the gate is still serving a client that left");
                }
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", ex);
            } finally {
                side.close();
            }
            final Throwable failure = failed.get();
            if (failure != null) {
                throw new IOException("the gate failed while serving", failure);
            }
        }
    }

    /** Harm guarded: a client stopping halfway holds a gate process for as long as it likes. */
    @Test
    void aClientStoppingHalfwayLosesItsConnectionAndIsAnsweredNothing() throws Exception {
        try (Served served =
                new Served(
                        java.time.Duration.ofMillis(200),
                        "POST /_matrix/client/v3/register HTTP/1.1\r\nHost: loc",
                        new java.util.concurrent.CountDownLatch(0))) {
            assertThat(served.client.getInputStream().read())
                    .as("the connection ends, with no answer")
                    .isEqualTo(-1);
            assertThat(served.ended()).as("the gate's process is free").isTrue();
            assertThat(served.failed.get()).as("nothing thrown").isNull();
        }
        assertThat(log.toString(StandardCharsets.UTF_8))
                .as("a client gone is no refusal")
                .isEmpty();
    }

    /**
     * Harm guarded: the watch fires on a request that arrived whole, and a client pausing between
     * two loses its connection though neither took long.
     */
    @Test
    void aClientWhoseRequestsEachArriveInTimeKeepsItsConnection() throws Exception {
        final java.time.Duration limit = java.time.Duration.ofMillis(6_000);
        try (Served served = new Served(limit)) {
            for (int i = 0; i < 2; i++) {
                Thread.sleep(3_500);
                served.say(WHOLE);
                assertThat(served.answer())
                        .as("request %d's answer", i)
                        .contains("HTTP/1.1 401")
                        .doesNotContain("Connection: close");
            }
        }
    }

    /** Harm guarded: closing for idling reads as a bad request: an answer and a line for nobody. */
    @Test
    void closingForIdlingIsNeverAnsweredOrLogged() throws Exception {
        final var hold = new java.util.concurrent.CountDownLatch(1);
        try (Served served =
                new Served(java.time.Duration.ofMillis(1), "POST / HTTP/1.1\r\nHost: loc", hold)) {
            assertThat(served.client.getInputStream().read()).as("no answer").isEqualTo(-1);
            assertThat(served.ended()).as("the gate's process is free").isTrue();
            assertThat(served.failed.get()).as("nothing thrown").isNull();
        } finally {
            hold.countDown();
        }
        assertThat(log.toString(StandardCharsets.UTF_8)).as("no line").isEmpty();
    }

    private static String address(final Ask ask) {
        try {
            return ask.address();
        } catch (final Ask.Refused ex) {
            throw new AssertionError(ex);
        }
    }

    /** Harm guarded: every sign-in fails with 502 and no log says what the host has to mend. */
    @Test
    void a502NamesItsReasonInTheLogAndNotToTheClient() throws Exception {
        final Path token = GateFiles.directory(env).resolve("admin-token");
        Files.setPosixFilePermissions(
                token, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        assert502("the gate's administrator token cannot be read: gate file is not private");

        GateFiles.write(token, adminToken, true);
        unreachable =
                new Failure(Exit.TEMPORARY, "homeserver not reachable for fixture\n: no such file");
        assert502("homeserver not reachable for *** : no such file");
    }

    private void assert502(final String reason) throws Exception {
        log.reset();
        assertThat(register(registration("alice"))).isEqualTo(502);
        assertThat(log.toString(StandardCharsets.UTF_8))
                .as("the log line")
                .startsWith("alice POST /_matrix/client/v3/register 502 " + reason)
                .hasLineCount(1)
                .doesNotContain(adminToken);
        assertThat(lastAnswer)
                .as("what the client reads")
                .contains("M_UNKNOWN")
                .doesNotContain("reachable", "token");
    }

    /** Harm guarded: the gate's own answer is appended to the half the client already has. */
    @Test
    void anAnswerThatBrokeOffGetsNothingAppendedAndStandsInTheLog() throws Exception {
        brokenOff =
                new GateService.BrokenOff(200, new java.io.IOException("socket request timed out"));
        final var out = new ByteArrayOutputStream();
        gate.serve(
                new ByteArrayInputStream(
                        wire("GET", "/_matrix/client/versions", "", "", "localhost", "")
                                .getBytes(StandardCharsets.UTF_8)),
                out);
        assertThat(out.size()).as("what the gate wrote itself").isZero();
        assertThat(log.toString(StandardCharsets.UTF_8))
                .isEqualTo(
                        "alice GET /_matrix/client/versions 200 the answer broke off: socket request"
                                + " timed out\n");
    }
}
