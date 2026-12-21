package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MainTest {

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();

    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    @Test
    @DisplayName("Without a verb it prints its usage and exits with 64")
    void noVerb() {
        final int exit = Main.run(new String[0], Map.of(), err, err);

        assertThat(exit).isEqualTo(Exit.USAGE);
        assertThat(stderr()).startsWith("usage: porelo-message-transport-matrix");
    }

    @Test
    @DisplayName("An unknown verb is refused with 64, naming it")
    void unknownVerb() {
        final int exit = Main.run(new String[] {"deliver-anywhere"}, Map.of(), err, err);

        assertThat(exit).isEqualTo(Exit.USAGE);
        assertThat(stderr()).contains("unknown verb 'deliver-anywhere'");
    }

    /** Harm guarded: a person running a verb by hand waits on a terminal for input never given. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "/dev/pts/3, true",
        "/dev/tty1, true",
        "pipe:[123456], false",
        "/tmp/transport-1.in, false",
        "/dev/null, false"
    })
    @DisplayName("A terminal on stdin is told from the pipe or file Porelo hands")
    void tellsATerminalOnStdin(
            final String target,
            final boolean terminal,
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir)
            throws java.io.IOException {
        final java.nio.file.Path link =
                java.nio.file.Files.createSymbolicLink(
                        dir.resolve("0"), java.nio.file.Path.of(target));

        assertThat(Main.isTerminal(link)).isEqualTo(terminal);
    }

    @Test
    @DisplayName("A stdin that is no link, or none, is not a terminal")
    void noLinkIsNoTerminal(@org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        assertThat(Main.isTerminal(dir.resolve("absent"))).isFalse();
    }

    private int runWithInput(final String input, final String... args) {
        return Main.run(
                args,
                Map.of(Config.HOMESERVER, "http://127.0.0.1:1"),
                new java.io.ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                err);
    }

    /** Harm guarded: a lifecycle verb reads a secret of the old way beside the input's. */
    @Test
    @DisplayName("A lifecycle verb takes the login Porelo kept from its input")
    void aLifecycleVerbReadsItsSecretsFromTheInput() {
        final int exit =
                runWithInput(
                        "{\"settings\":{\"homeserver\":\"http://gate.localhost:1\"},\"secrets\":{\""
                                + Config.LOGIN
                                + "\":\"bob\"}}",
                        "enroll",
                        "--project",
                        "p",
                        "--conversation",
                        "c",
                        "--task",
                        "porelo-p-t",
                        "--login",
                        "ann");

        assertThat(exit).as(stderr()).isEqualTo(Exit.CONFIG);
        assertThat(stderr())
                .as("the input's login, which the one asked for must match")
                .contains("--login ann does not match PORELO_MATRIX_LOGIN");
    }

    /** Harm guarded: a removed verb still runs instead of failing closed as an unknown verb. */
    @ParameterizedTest
    @ValueSource(
            strings = {"publish", "machine-token", "admit", "dismiss", "keep-room", "drop-room"})
    @DisplayName("Each removed verb is refused with 64 as an unknown verb")
    void removedVerbsAreRefusedAsUnknown(final String verb) {
        final int exit = Main.run(new String[] {verb}, Map.of(), err, err);

        assertThat(exit).as(stderr()).isEqualTo(Exit.USAGE);
        assertThat(stderr())
                .as("refused as an unknown verb")
                .contains("unknown verb '" + verb + "'");
    }

    /** Harm guarded: a draft handed the new way is checked as something else. */
    @Test
    @DisplayName("settings reads the draft from the new way's object")
    void settingsReadsTheDraftFromTheInput() throws java.io.IOException {
        final int exit = runWithInput("{\"settings\":{\"tls_verify\":\"on\"}}", "settings");

        assertThat(exit).as("a draft's faults are findings").isEqualTo(Exit.OK);
        assertThat(MatrixClient.JSON.readTree(outBytes.toByteArray()).path("refused").toString())
                .contains("tls_verify");
    }

    private String stderr() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    /**
     * Harm guarded: members reads no secrets from its input, so it answers nobody for every room,
     * or the command line never reaches it.
     */
    @Test
    @DisplayName("members takes its secrets from the input and asks the homeserver with them")
    void membersReadsItsSecretsFromTheInput() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"user_id\":\"@porelo.hosta:example.org\"}")
                    .answer(200, "{\"room_id\":\"!room:example.org\"}")
                    .answer(200, "{\"joined_rooms\":[]}");

            final int exit =
                    Main.run(
                            new String[] {"members", "--project", "demo", "--conversation", "c"},
                            Map.of(),
                            new java.io.ByteArrayInputStream(
                                    ("{\"settings\":{\"homeserver\":\""
                                                    + homeserver
                                                            .url()
                                                            .replace("127.0.0.1", "gate.localhost")
                                                    + "\"},"
                                                    + "\"secrets\":{\""
                                                    + Config.ADMIN_TOKEN
                                                    + "\":\"from-the-input\",\"PORELO_MATRIX_LOGIN\":\"hosta\"}}")
                                            .getBytes(StandardCharsets.UTF_8)),
                            new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                            err);

            assertThat(exit).as(stderr()).isZero();
            assertThat(outBytes.toString(StandardCharsets.UTF_8))
                    .as("the room, read with the input's secrets")
                    .isEqualTo("{\"room\":\"#porelo-demo+c:example.org\",\"members\":[]}\n");
            assertThat(homeserver.requests())
                    .as("asked as the login, with the token from the input")
                    .isNotEmpty()
                    .allSatisfy(
                            request ->
                                    assertThat(request.authorization())
                                            .isEqualTo("Bearer from-the-input"));
        }
    }
}
