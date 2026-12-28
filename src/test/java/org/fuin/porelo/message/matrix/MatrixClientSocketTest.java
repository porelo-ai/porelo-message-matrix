package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Harm guarded: malformed socket HTTP loses messages or tokens, or leaves the caller hung. */
@Timeout(10)
class MatrixClientSocketTest {

    @TempDir private Path dir;

    private MatrixClient client(final String token) throws Failure {
        return new MatrixClient(
                new Config(URI.create("unix:" + dir.resolve("hs.sock")), token),
                List.of(dir.resolve("unreadable-tcp-table")));
    }

    @Test
    void getSendsTokenAndReadsContentLength() throws Exception {
        try (FakeSocketHomeserver server =
                new FakeSocketHomeserver(
                        dir.resolve("hs.sock"),
                        "HTTP/1.1 200 OK\r\ncOnTeNt-LeNgTh: 11\r\n\r\n{\"ok\":true}")) {
            assertThat(
                            client("syt_token")
                                    .get(RawAsk.get("/_matrix/test?q=%2F"))
                                    .path("ok")
                                    .asBoolean())
                    .as("the socket's JSON answer")
                    .isTrue();
            assertThat(server.request())
                    .as("one authenticated HTTP request without a body")
                    .startsWith("GET /_matrix/test?q=%2F HTTP/1.1\r\n")
                    .contains(
                            "Host: localhost\r\n",
                            "Authorization: Bearer syt_token\r\n",
                            "Connection: close\r\n")
                    .doesNotContain("Content-Length:", "Content-Type:");
        }
    }

    @Test
    void postSendsUtf8BodyWithoutAToken() throws Exception {
        try (FakeSocketHomeserver server =
                new FakeSocketHomeserver(
                        dir.resolve("hs.sock"),
                        "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n{\"ok\":true}")) {
            final var body = MatrixClient.JSON.createObjectNode().put("text", "café");
            assertThat(client("").post(RawAsk.post("/_matrix/login"), body).path("ok").asBoolean())
                    .as("a response delimited by close")
                    .isTrue();
            assertThat(server.request())
                    .as("UTF-8 length and body, with no credential before login")
                    .startsWith("POST /_matrix/login HTTP/1.1\r\n")
                    .contains(
                            "Content-Type: application/json\r\n",
                            "Content-Length: "
                                    + MatrixClient.JSON.writeValueAsBytes(body).length
                                    + "\r\n")
                    .endsWith(MatrixClient.JSON.writeValueAsString(body))
                    .doesNotContain("Authorization:");
        }
    }

    @Test
    void chunkedAnswerIsDecoded() throws Exception {
        try (FakeSocketHomeserver server =
                new FakeSocketHomeserver(
                        dir.resolve("hs.sock"),
                        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5;ext=yes\r\n{\"ok\"\r\n6\r\n:true}\r\n0\r\nX-Trailer: done\r\n\r\n")) {
            assertThat(client("").get(RawAsk.get("/_matrix/test")).path("ok").asBoolean())
                    .as("chunk framing and trailers do not enter the JSON")
                    .isTrue();
            assertThat(server.request()).as("the request reached the socket").startsWith("GET ");
        }
    }

    @Test
    void stalledBodyEndsAtTheRequestDeadline() throws Exception {
        try (FakeSocketHomeserver server =
                new FakeSocketHomeserver(
                        dir.resolve("hs.sock"),
                        "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{",
                        true)) {
            final SocketWire wire = new SocketWire(dir.resolve("hs.sock"), Duration.ofSeconds(10));
            final HttpRequest.Builder request =
                    HttpRequest.newBuilder(URI.create("http://localhost/_matrix/test"))
                            .timeout(Duration.ofMillis(100))
                            .GET();
            assertThatThrownBy(() -> wire.send(MatrixRoutes.VERSIONS, request))
                    .as("a peer that withholds the end of a body cannot hang a verb")
                    .isInstanceOf(HttpTimeoutException.class);
            assertThat(server.request())
                    .as("the socket accepted the request before it stalled")
                    .startsWith("GET ");
        }
    }

    @Test
    void unreachableSocketIsTemporary() throws Failure {
        final MatrixClient client = client("t");
        assertThatThrownBy(() -> client.get(RawAsk.get("/_matrix/test")))
                .as("an unreachable socket can be retried like TCP")
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode())
                                    .as("temporary failure")
                                    .isEqualTo(Exit.TEMPORARY);
                            assertThat(failure)
                                    .as("the existing unreachable message")
                                    .hasMessageContaining("not reachable");
                        });
    }

    /** Harm guarded: a homeserver has a token, or a line of its own, written to a log. */
    @Test
    void whatTheHomeserverSendsBackInAnIdOrALengthIsNotShown() throws Exception {
        final String token = "9".repeat(30);
        try (FakeSocketHomeserver server =
                new FakeSocketHomeserver(
                        dir.resolve("hs.sock"),
                        "HTTP/1.1 403 Forbidden\r\nContent-Length: 2\r\n\r\n{}")) {
            assertThatThrownBy(
                            () ->
                                    client(token)
                                            .put(
                                                    Ask.of(
                                                            MatrixRoutes.SET_STATE,
                                                            "!" + token + "\nFORGED",
                                                            "m.x"),
                                                    MatrixClient.JSON.createObjectNode()))
                    .hasMessageContaining("answered 403")
                    .message()
                    .hasLineCount(1)
                    .doesNotContain(token);
        }
        try (FakeSocketHomeserver server =
                new FakeSocketHomeserver(
                        dir.resolve("hs.sock"),
                        "HTTP/1.1 200 OK\r\nContent-Length: " + token + "\r\n\r\n")) {
            assertThatThrownBy(
                            () ->
                                    client(token)
                                            .post(
                                                    RawAsk.post("/_matrix/x"),
                                                    MatrixClient.JSON.createObjectNode()))
                    .hasMessageContaining("invalid HTTP body length")
                    .message()
                    .doesNotContain(token);
        }
    }

    /** Harm guarded: a header no JDK takes ends a verb without a word. */
    @Test
    void headersTheJdkRefusesDoNotEndTheVerb() throws Exception {
        try (FakeSocketHomeserver server =
                new FakeSocketHomeserver(
                        dir.resolve("hs.sock"),
                        "HTTP/1.1 200 OK\r\nX: 1\r\n X: 2\r\nContent-Length: 2\r\n\r\n{}")) {
            assertThat(client("t").get(RawAsk.get("/_matrix/x")).isEmpty()).isTrue();
        }
    }
}
