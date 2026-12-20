package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DescribeTest {

    /** Every function contract Transport 1 knows; a function outside it is refused. */
    private static final List<String> CONTRACT_FUNCTIONS =
            List.of(
                    "send",
                    "poll",
                    "receipt",
                    "read",
                    "setup",
                    "enroll",
                    "retire",
                    "join",
                    "part",
                    "members",
                    "clear",
                    "settings",
                    "admit",
                    "dismiss");

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    private int describe(final String... args) {
        final String[] all = new String[args.length + 1];
        all[0] = "describe";
        System.arraycopy(args, 0, all, 1, args.length);
        // No environment at all: describe reads nothing.
        return Main.run(
                all,
                Map.of(),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName(
            "It prints one JSON object with every field the contract names, reading no configuration")
    void describesItself() throws IOException {
        assertThat(describe()).as(errBytes.toString(StandardCharsets.UTF_8)).isEqualTo(Exit.OK);

        final JsonNode description = MatrixClient.JSON.readTree(outBytes.toByteArray());
        assertThat(description.path("adapter").asText()).isEqualTo("matrix");
        assertThat(description.has("scheme"))
                .as("the transport's name is its adapter's alone")
                .isFalse();
        assertThat(description.path("poll").asBoolean(false)).isTrue();
        assertThat(description.path("max_bytes").asInt()).isEqualTo(Describe.MAX_BYTES);
        assertThat(description.path("shown").asBoolean(false)).as("send takes --shown").isTrue();
        assertThat(description.path("persons").asBoolean(false))
                .as("poll takes --persons")
                .isTrue();
        assertThat(description.path("direct").asBoolean(false))
                .as("poll takes --direct, send --to @user")
                .isTrue();
        assertThat(description.path("waits").asBoolean(false)).as("poll takes --wait").isTrue();
        assertThat(description.path("mention").asBoolean(false))
                .as("send takes --mention")
                .isTrue();
        assertThat(description.path("display").asBoolean(false))
                .as("enroll takes --display")
                .isTrue();
        assertThat(description.path("conversations").asBoolean(false))
                .as("setup takes --conversation, and there is close")
                .isTrue();
        assertThat(description.path("secrets").asText())
                .as("the secrets are taken on the input")
                .isEqualTo("input");
        assertThat(description.path("hosts").isArray()).isTrue();
        assertThat(description.path("lifecycle"))
                .as("the lifecycle verbs Porelo may run")
                .extracting(JsonNode::asText)
                .containsExactly(
                        "setup",
                        "enroll",
                        "retire",
                        "join",
                        "part",
                        "clear",
                        "members",
                        "settings");
        assertThat(description.path("takes"))
                .as("central lifecycle verbs take --login")
                .extracting(JsonNode::asText)
                .containsExactly("login");
    }

    /**
     * Harm guarded: a host offers a person a socket that is not the homeserver's, or keeps the
     * conversation by a command the transport does not run, so a restore finds nothing.
     */
    @Test
    @DisplayName("describe names the host's client socket and the commands that keep the data")
    void describeNamesTheSocketAndTheKeepingCommands() throws IOException {
        describe();
        final JsonNode description = MatrixClient.JSON.readTree(outBytes.toByteArray());

        assertThat(description.path("sockets").toString())
                .as("one socket, the homeserver's client socket")
                .isEqualTo(
                        "[{\"role\":\"homeserver\",\"path\":\"/run/porelo-matrix/client.sock\"}]");
        assertThat(description.path("keeps").toString())
                .as("backup and restore, each with the directory as its own argument")
                .isEqualTo(
                        "{\"backup\":[\"backup\",\"<dir>\"],\"restore\":[\"restore\",\"<dir>\"]}");
    }

    /** Harm guarded: Porelo needs the declared dependency to explain a start while it waits. */
    @Test
    void describeNamesWhatAStartWaitsOn() throws IOException {
        describe();
        final JsonNode description = MatrixClient.JSON.readTree(outBytes.toByteArray());

        assertThat(description.path("waitsOn").asText())
                .as("describe names the dependency a start waits on")
                .isEqualTo("the room's homeserver")
                .hasSizeLessThanOrEqualTo(80)
                .doesNotContain("\n", "\r");
    }

    /**
     * Harm guarded: central lifecycle verbs must accept {@code --login <name>} so each person can
     * manage its own accounts; an unsanitized name would go into a Matrix user id's localpart.
     */
    @Test
    @DisplayName("Central lifecycle verbs take --login and refuse invalid" + " characters with 78")
    void lifecycleVerbsTakeLogin() {
        for (final String[] args :
                new String[][] {
                    {"setup", "--project", "p", "--login", "node-1"},
                    {"enroll", "--project", "p", "--task", "porelo-p-t", "--login", "node-1"},
                    {"retire", "--project", "p", "--task", "t", "--login", "node-1"},
                    {"join", "--project", "p", "--person", "n", "--login", "node-1"},
                    {"clear", "--project", "p", "--login", "node-1"}
                }) {
            final ByteArrayOutputStream err = new ByteArrayOutputStream();
            final int exit =
                    Main.run(
                            args,
                            Map.of(),
                            new ByteArrayInputStream("{".getBytes(StandardCharsets.UTF_8)),
                            new PrintStream(OutputStream.nullOutputStream()),
                            new PrintStream(err, true, StandardCharsets.UTF_8));
            assertThat(exit)
                    .as("%s: %s", String.join(" ", args), err.toString(StandardCharsets.UTF_8))
                    .isEqualTo(Exit.CONFIG);
        }
        for (final String bad : new String[] {"", "Has Spaces", "-dash", "a:b", "a@b", "\u212A"}) {
            final int exit =
                    Main.run(
                            new String[] {"setup", "--project", "p", "--login", bad},
                            Map.of(),
                            new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)),
                            new PrintStream(OutputStream.nullOutputStream()),
                            new PrintStream(OutputStream.nullOutputStream()));
            assertThat(exit).as(bad).isEqualTo(Exit.CONFIG);
        }
    }

    /** Harm guarded: malformed part arguments must be refused before any account is changed. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "part --project p",
                "part --project p --person n --reset",
                "part --project p --person n --machine Node-1",
                "part --project p --person n --task t"
            })
    @DisplayName("part requires --person and refuses --reset, --machine and --task")
    void partRefusesArgumentsOutsideItsShape(final String line) {
        final int exit =
                Main.run(
                        line.split(" "),
                        Map.of(),
                        new ByteArrayInputStream("{".getBytes(StandardCharsets.UTF_8)),
                        new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                        new PrintStream(errBytes, true, StandardCharsets.UTF_8));

        assertThat(exit).as("%s must stop before reading settings", line).isEqualTo(Exit.USAGE);
        assertThat(errBytes.toString(StandardCharsets.UTF_8))
                .as("part is recognized and explains the allowed arguments")
                .contains("usage: part");
        assertThat(outBytes.toString(StandardCharsets.UTF_8))
                .as("a refused command produces no success answer")
                .isEmpty();
    }

    /**
     * Harm guarded: a valid part invocation must reach lifecycle dispatch instead of doing nothing.
     */
    @Test
    @DisplayName("part with --person and --loopback-only reaches the settings check")
    void partReachesTheLifecycle() {
        final int exit =
                Main.run(
                        new String[] {"part", "--project", "p", "--person", "n", "--loopback-only"},
                        Map.of(),
                        new ByteArrayInputStream("{".getBytes(StandardCharsets.UTF_8)),
                        new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                        new PrintStream(errBytes, true, StandardCharsets.UTF_8));

        assertThat(exit)
                .as("valid part arguments reach the malformed settings")
                .isEqualTo(Exit.CONFIG);
    }

    /** Harm guarded: part must never kick or lock a machinery account. */
    @Test
    @DisplayName("part refuses a person's name beginning with porelo")
    void partRefusesAMachineryName() {
        final int exit =
                Main.run(
                        new String[] {"part", "--project", "p", "--person", "porelo-admin"},
                        Map.of(),
                        new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)),
                        new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                        new PrintStream(errBytes, true, StandardCharsets.UTF_8));

        assertThat(exit)
                .as("a machinery name is refused before provisioning")
                .isEqualTo(Exit.USAGE);
        assertThat(errBytes.toString(StandardCharsets.UTF_8))
                .as("the refusal explains the protected namespace")
                .contains("a person's name must not begin with 'porelo'");
    }

    @Test
    @DisplayName(
            "It claims no fact it cannot prove yet, and confirms reading, which receipt answers")
    void claimsNothingUnproven() throws IOException {
        describe();

        final JsonNode description = MatrixClient.JSON.readTree(outBytes.toByteArray());
        assertThat(description.path("attests").isArray()).isTrue();
        assertThat(description.path("attests")).isEmpty();
        assertThat(description.path("confirms").asText()).isEqualTo("read");
    }

    /**
     * Harm guarded: Porelo refuses a transport whose description names no service, lacks {@code
     * send} or names a function the contract does not know, and grants it nothing: no polling, no
     * lent credential. A function listed but refused by the executable breaks the feature that
     * needs it.
     */
    @Test
    @DisplayName(
            "It names one transport service of contract Transport 1 with the functions it runs")
    void describesItsTransportService() throws IOException {
        assertThat(describe()).as(errBytes.toString(StandardCharsets.UTF_8)).isEqualTo(Exit.OK);
        final JsonNode description = MatrixClient.JSON.readTree(outBytes.toByteArray());

        assertThat(description.path("adapter").asText())
                .as("the suffix of porelo-message-transport-<name>")
                .isEqualTo("matrix");
        assertThat(description.has("git")).as("a transport hosts no git").isFalse();
        assertThat(description.path("services")).as("exactly one service").hasSize(1);
        final JsonNode service = description.path("services").path(0);
        assertThat(service.path("name").asText()).isEqualTo("transport");
        assertThat(service.path("contract").asText()).isEqualTo("Transport");
        assertThat(service.path("version").isInt() && service.path("version").asInt() == 1)
                .as("version is the number 1: %s", service.path("version"))
                .isTrue();
        assertThat(service.path("credentialKinds"))
                .as("the only credential kind is token")
                .extracting(JsonNode::asText)
                .containsExactly("token");
        final List<String> functions = texts(service.path("functions"));
        assertThat(functions)
                .as("the functions this transport runs")
                .containsExactly(
                        "send",
                        "poll",
                        "receipt",
                        "read",
                        "setup",
                        "enroll",
                        "retire",
                        "join",
                        "part",
                        "clear",
                        "members",
                        "settings");
        assertThat(CONTRACT_FUNCTIONS)
                .as("every function is one the contract knows")
                .containsAll(functions);
    }

    /**
     * Harm guarded: the contract refuses a description whose {@code poll}, {@code confirms} or
     * {@code lifecycle} disagree with its functions, and a host or room command listed as a
     * function would be run by Porelo where it was never meant.
     */
    @Test
    @DisplayName(
            "Its poll, confirms and lifecycle agree with its functions, and no host command is one")
    void itsFunctionsAgreeWithTheRestOfTheDescription() throws IOException {
        describe();
        final JsonNode description = MatrixClient.JSON.readTree(outBytes.toByteArray());
        final List<String> functions =
                texts(description.path("services").path(0).path("functions"));

        assertThat(description.path("poll").asBoolean(false)).as("poll is announced").isTrue();
        assertThat(functions).as("poll true needs poll").contains("poll");
        assertThat(description.path("confirms").asText()).as("confirms read").isEqualTo("read");
        assertThat(functions)
                .as("confirms read needs receipt and read")
                .contains("receipt", "read");
        assertThat(functions)
                .as("every lifecycle verb is a function")
                .containsAll(texts(description.path("lifecycle")));
        assertThat(functions)
                .as("the host and room commands stay outside describe")
                .doesNotContainAnyElementsOf(
                        List.of(
                                "describe",
                                "check",
                                "rename",
                                "room",
                                "homeserver-token",
                                "gate",
                                "expel",
                                "keep-room",
                                "drop-room",
                                "backup",
                                "restore"));
    }

    private static List<String> texts(final JsonNode array) {
        final List<String> texts = new ArrayList<>();
        array.forEach(node -> texts.add(node.asText()));
        return texts;
    }

    @Test
    @DisplayName("Arguments it does not take are 64")
    void noArguments() {
        assertThat(describe("--verbose")).isEqualTo(Exit.USAGE);
    }

    /**
     * Harm guarded: a Porelo reading no {@code lent} lends nothing, so a person's first setup on a
     * homeserver elsewhere can never register; and a verb listed beyond these sends the person's
     * token where it is not needed.
     */
    @Test
    void theRegistrationTokenIsBorrowedForTheVerbsThatRegisterAlone() throws IOException {
        assertThat(describe()).as(errBytes.toString(StandardCharsets.UTF_8)).isEqualTo(Exit.OK);
        final JsonNode credentials =
                MatrixClient.JSON
                        .readTree(outBytes.toString(StandardCharsets.UTF_8))
                        .path("credentials");
        assertThat(credentials)
                .as("the task's token, and the registration token lent to two verbs")
                .extracting(JsonNode::toString)
                .containsExactly(
                        "{\"name\":\"" + Config.ACCESS_TOKEN + "\",\"as\":\"env\"}",
                        "{\"name\":\""
                                + Config.REGISTRATION_TOKEN
                                + "\",\"as\":\"env\",\"lent\":[\"setup\",\"enroll\"]}");
    }
}
