package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A project's settings: only this machine's homeserver behind its gate, and the environment the
 * lifecycle prints for Porelo to keep.
 */
class SettingsTest {

    private static final URI URL = URI.create("unix:/run/porelo-matrix/client.sock");

    private static Settings settings(final String json) throws Failure {
        return Settings.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    /** Harm guarded: an inherited login makes the account's own homeserver's poll a login's. */
    @Test
    @DisplayName("The printed environment names the homeserver, the token and an empty login")
    void environmentIsComplete() throws Failure {
        final Map<String, String> env = new HashMap<>(Map.of(Config.LOGIN, "mallory"));

        env.putAll(settings("{}").environment(URL, "t"));

        assertThat(env)
                .containsEntry(Config.HOMESERVER, URL.toString())
                .containsEntry(Config.ACCESS_TOKEN, "t")
                .containsEntry(Config.LOGIN, "");
        assertThat(settings("{}").environment(URL, "t"))
                .as("no certificate setting is printed any more")
                .containsOnlyKeys(Config.HOMESERVER, Config.ACCESS_TOKEN, Config.LOGIN);
    }

    /** Harm guarded: a project's tokens and passwords go to a homeserver that is not porelo's. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "https://matrix.example.org",
                "https://a.localhost",
                "http://matrix.example.org",
                "http://192.168.1.10:8008",
                "http://localhost.example.org",
                "http://127.0.0.1:8008",
                "http://localhost:8008",
                "http://[::1]:8008",
                "http://gate.localhost:0",
                "http://gate.localhost:70000",
                "http://gate.localhost:8008/extra",
                "http://-a.localhost",
                "http://a_b.localhost",
                "unix:/run/porelo-matrix//client.sock",
                "unix:/run/porelo-matrix/../porelo-matrix/client.sock",
                "unix:/run/porelo-matrix/./client.sock",
                "unix:/run/porelo-matrix/client%2esock"
            })
    @DisplayName("A homeserver that is not this machine's behind its gate is refused with 78")
    void anyOtherHomeserverIsRefused(final String url) {
        assertThatThrownBy(() -> settings("{\"homeserver\":\"" + url + "\"}"))
                .as(url)
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"unix:/run/porelo-matrix/client.sock", "http://a.localhost:8008"})
    @DisplayName("This machine's gate, as a socket or a name under .localhost, is taken")
    void theGateIsTaken(final String url) throws Failure {
        assertThat(settings("{\"homeserver\":\"" + url + "\"}").homeserver())
                .as(url)
                .hasToString(url);
    }

    /** Harm guarded: a token travels to a server over TLS this transport no longer checks. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"https://matrix.example.org", "https://a.localhost:8448"})
    @DisplayName("An https homeserver in the environment is refused with 78")
    void httpsInTheEnvironmentIsRefused(final String url) {
        assertThatThrownBy(
                        () -> Config.from(Map.of(Config.HOMESERVER, url, Config.ACCESS_TOKEN, "t")))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "http://127.0.0.1:8008",
                "http://localhost:8008",
                "http://a.localhost:8008",
                "http://[::1]:8008",
                "unix:/run/matrix.sock"
            })
    @DisplayName("The environment takes this machine's loopback and sockets")
    void loopbackInTheEnvironmentIsTaken(final String url) throws Failure {
        assertThat(
                        Config.from(Map.of(Config.HOMESERVER, url, Config.ACCESS_TOKEN, "t"))
                                .homeserver())
                .as(url)
                .hasToString(url);
    }

    /**
     * Harm guarded: a socket resolved against a caller's working directory reaches the wrong
     * server.
     */
    @Test
    void relativeSocketIsRefused() {
        assertThatThrownBy(() -> settings("{\"homeserver\":\"unix:relative/path\"}"))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG);
                            assertThat(failure).hasMessageContaining("absolute");
                        });
    }

    /**
     * Harm guarded: a setting of the removed outside homeserver is silently ignored, and the
     * project believes its certificate or room is used.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "{\"room\":\"#p:example.org\"}",
                "{\"homeserver\":\"unix:/run/matrix.sock\",\"room\":\"#p:example.org\"}",
                "{\"ca_file\":\"/etc/ssl/intranet.pem\"}",
                "{\"tls_verify\":false}",
                "{\"tls_verify\":\"on\"}",
                "{\"ca_certificate\":\"-----BEGIN\"}",
                "{\"registration_token_file\":\"/run/token\"}"
            })
    @DisplayName("room, ca_file, tls_verify and every other key are refused with 78")
    void everyKeyButTheHomeserverIsRefused(final String json) {
        assertThatThrownBy(() -> settings(json))
                .as(json)
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG);
                            assertThat(failure).hasMessageContaining("does not know");
                        });
    }
}
