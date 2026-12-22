package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.messaging.transport.SettingsAnswer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code settings}, which Porelo asks while a person edits a project file: every finding at once,
 * what the transport would refuse anywhere apart from what only this machine lacks.
 */
class SettingsCheckTest {

    private int exit;

    private JsonNode check(final String settings, final Map<String, String> env)
            throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        exit =
                Main.run(
                        new String[] {"settings"},
                        env,
                        new ByteArrayInputStream(settings.getBytes(StandardCharsets.UTF_8)),
                        new PrintStream(out, true, StandardCharsets.UTF_8),
                        new PrintStream(OutputStream.nullOutputStream()));
        ContractForm.holds(out.toString(StandardCharsets.UTF_8), SettingsAnswer::read);
        return MatrixClient.JSON.readTree(out.toByteArray());
    }

    private JsonNode check(final String settings) throws IOException {
        return check(settings, Map.of());
    }

    private JsonNode offline(final String settings) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        exit =
                Main.run(
                        new String[] {"settings", "--loopback-only"},
                        Map.of(),
                        new ByteArrayInputStream(settings.getBytes(StandardCharsets.UTF_8)),
                        new PrintStream(out, true, StandardCharsets.UTF_8),
                        new PrintStream(OutputStream.nullOutputStream()));
        ContractForm.holds(out.toString(StandardCharsets.UTF_8), SettingsAnswer::read);
        return MatrixClient.JSON.readTree(out.toByteArray());
    }

    /** Harm guarded: an offline project's draft passes with a homeserver beyond this machine. */
    @Test
    @DisplayName("For an offline project, the gate's socket is refused, a .localhost gate is not")
    void offlineRefusesASocket() throws IOException {
        final String settings = "{\"homeserver\":\"unix:/run/matrix.sock\"}";
        assertThat(texts(check(settings).path("refused")))
                .as("the gate's socket is valid")
                .isEmpty();
        assertThat(exit).as("a draft's faults are findings, not a failure").isEqualTo(Exit.OK);
        assertThat(texts(offline(settings).path("refused")))
                .as("a socket is not an offline project's own loopback homeserver")
                .anyMatch(text -> text.contains("only this machine's loopback"));
        assertThat(
                        texts(
                                offline("{\"homeserver\":\"http://host-a.localhost:8008\"}")
                                        .path("refused")))
                .as("a gate under .localhost is loopback")
                .isEmpty();
    }

    private static List<String> texts(final JsonNode array) {
        return array.valueStream().map(JsonNode::asText).toList();
    }

    @Test
    @DisplayName("Settings setup takes answer nothing refused and nothing to warn of")
    void clean() throws IOException {
        for (final String settings :
                List.of("", "{}", "{\"homeserver\":\"unix:/run/porelo-matrix/client.sock\"}")) {
            final JsonNode answer = check(settings);
            assertThat(exit).as(settings).isEqualTo(Exit.OK);
            assertThat(texts(answer.path("refused"))).as(settings).isEmpty();
            assertThat(texts(answer.path("warnings"))).as(settings).isEmpty();
        }
    }

    /**
     * Harm guarded: an editor accepts a setting of the removed outside homeserver, and a person
     * commits a project file that setup then refuses.
     */
    @Test
    @DisplayName("Everything setup would refuse is named, all of it at once")
    void everythingRefusedAtOnce() throws IOException {
        final JsonNode answer =
                check(
                        "{\"homeserver\":\"https://matrix.example.org\",\"ca_file\":\"/ca.pem\","
                                + "\"tls_verify\":\"on\",\"room\":\"#p:example.org\","
                                + "\"ca_certificate\":\"x\",\"registration_token_file\":\"/t\"}");

        assertThat(exit).isEqualTo(Exit.OK);
        assertThat(texts(answer.path("refused")))
                .hasSize(6)
                .anySatisfy(t -> assertThat(t).contains("'ca_file'"))
                .anySatisfy(t -> assertThat(t).contains("'tls_verify'"))
                .anySatisfy(t -> assertThat(t).contains("'room'"))
                .anySatisfy(t -> assertThat(t).contains("'ca_certificate'"))
                .anySatisfy(t -> assertThat(t).contains("'registration_token_file'"))
                .anySatisfy(t -> assertThat(t).contains("https://matrix.example.org"));
    }

    @Test
    @DisplayName("Not a JSON object is refused as such; an argument is 64")
    void shape() throws IOException {
        assertThat(texts(check("[1]").path("refused")))
                .singleElement()
                .asString()
                .contains("not a JSON object");
        assertThat(texts(check("{").path("refused")))
                .singleElement()
                .asString()
                .contains("not JSON");
        assertThat(
                        Main.run(
                                new String[] {"settings", "extra"},
                                Map.of(),
                                new ByteArrayInputStream(new byte[0]),
                                new PrintStream(OutputStream.nullOutputStream()),
                                new PrintStream(OutputStream.nullOutputStream())))
                .isEqualTo(Exit.USAGE);
    }

    /** Harm guarded: an inherited homeserver or login changes what the check answers. */
    @Test
    @DisplayName("It reads no environment: an inherited setting changes nothing it answers")
    void noEnvironment() throws IOException {
        final JsonNode answer =
                check(
                        "{}",
                        Map.of(
                                Config.HOMESERVER,
                                "unix:/run/porelo-matrix/client.sock",
                                Config.ACCESS_TOKEN,
                                "a",
                                Config.LOGIN,
                                "ann"));

        assertThat(texts(answer.path("refused"))).isEmpty();
        assertThat(texts(answer.path("warnings"))).isEmpty();
        assertThat(answer.path("instance").asText())
                .isEqualTo("unix:/run/porelo-matrix/client.sock");
    }

    /**
     * Harm guarded: setup runs against a room or a homeserver that this transport no longer has.
     */
    @Test
    @DisplayName("setup refuses a room with 78, and no conversation with 64")
    void setupRefusesWhatWent() throws IOException {
        for (final String settings : List.of("{\"room\":\"#p:example.org\"}")) {
            final ByteArrayOutputStream err = new ByteArrayOutputStream();
            assertThat(
                            Main.run(
                                    new String[] {
                                        "setup",
                                        "--project",
                                        "p",
                                        "--conversation",
                                        "c",
                                        "--login",
                                        "ann"
                                    },
                                    Map.of(),
                                    new ByteArrayInputStream(
                                            settings.getBytes(StandardCharsets.UTF_8)),
                                    new PrintStream(OutputStream.nullOutputStream()),
                                    new PrintStream(err, true, StandardCharsets.UTF_8)))
                    .as("%s: %s", settings, err)
                    .isEqualTo(Exit.CONFIG);
        }
        assertThat(
                        Main.run(
                                new String[] {"setup", "--project", "p", "--login", "ann"},
                                Map.of(),
                                new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)),
                                new PrintStream(OutputStream.nullOutputStream()),
                                new PrintStream(OutputStream.nullOutputStream())))
                .as("a setup with no conversation")
                .isEqualTo(Exit.USAGE);
    }

    /**
     * Harm guarded: Porelo finds an instance to lend a registration token from, or to hold a
     * person's credential at, which no homeserver here uses.
     */
    @Test
    @DisplayName("settings prints the server, and never a lent token's or a person's instance")
    void settingsPrintsOnlyTheServer() throws IOException {
        final JsonNode gate = check("{\"homeserver\":\"http://host-a.localhost:8008\"}");
        final JsonNode own = check("{}");

        assertThat(exit).isEqualTo(Exit.OK);
        assertThat(gate.path("instance").asText()).isEqualTo("http://host-a.localhost:8008/");
        assertThat(own.path("instance").asText())
                .as("no homeserver named is this machine's, behind its gate")
                .isEqualTo("unix:/run/porelo-matrix/client.sock");
        assertThat(own.path("feature").asText())
                .as("porelod holds the installation's feature for its homeserver")
                .isEqualTo("matrix");
        assertThat(gate.has("feature")).as("no feature for another homeserver").isFalse();
        for (final JsonNode answer : List.of(gate, own)) {
            assertThat(answer.has("lent") || answer.has("person")).as(answer.toString()).isFalse();
        }
    }
}
