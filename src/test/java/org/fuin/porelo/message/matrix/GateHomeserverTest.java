package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The gate's own connections to the homeserver's private socket. */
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
        final Path socket = GateFiles.runtime(env).resolve("homeserver.sock");
        final var homeserver = new FakeSocketHomeserver(socket, answer);
        Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"));
        return homeserver;
    }

    /** Harm guarded: while the homeserver is down, the gate's log names a path and no reason. */
    @Test
    void aMissingSocketIsSaidSo() {
        assertThatThrownBy(() -> new GateHomeserver(env).client(""))
                .hasMessageContaining("the homeserver's socket is not there");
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
