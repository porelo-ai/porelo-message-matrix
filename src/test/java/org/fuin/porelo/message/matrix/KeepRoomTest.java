package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The commands {@code keep-room} and {@code drop-room}: their input and the answers they print. */
class KeepRoomTest {

    private static final String TOKEN_INPUT =
            "{\"secrets\":{\"" + Config.ADMIN_TOKEN + "\":\"the-administrators-token\"}}";

    @TempDir private Path dir;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(final String input, final String... args) {
        return Main.run(
                args,
                Map.of("XDG_CONFIG_HOME", dir.toString()),
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private void gate() throws IOException {
        Files.createDirectories(dir.resolve("porelo/matrix"));
        Files.writeString(dir.resolve("porelo/matrix/homeserver.conf"), GateFiles.MODE + "=1\n");
    }

    private String error() {
        return err.toString(StandardCharsets.UTF_8);
    }

    private static String[] verb(final String verb) {
        return "keep-room".equals(verb)
                ? new String[] {verb, "--project", "demo", "--persons", "alice"}
                : new String[] {verb, "--project", "demo"};
    }

    /**
     * Harm guarded: on a machine with no gate a verb starts or registers a homeserver of the
     * person's, which is what expel does there.
     */
    @ParameterizedTest
    @ValueSource(strings = {"keep-room", "drop-room"})
    void withoutAGateItIsRefusedAndNothingStarts(final String verb) {
        assertThat(run(TOKEN_INPUT, verb(verb))).as(error()).isEqualTo(Exit.NOT_PERMITTED);
        assertThat(out.toString(StandardCharsets.UTF_8)).as("no answer").isEmpty();
        assertThat(dir).as("no file of a homeserver was made").isEmptyDirectory();
    }

    /** Harm guarded: a verb acts with whatever token it finds, or with none. */
    @ParameterizedTest
    @ValueSource(strings = {"keep-room", "drop-room"})
    void withoutTheTokenOnTheInputItIsRefused(final String verb) throws IOException {
        gate();
        assertThat(run("{\"secrets\":{}}", verb(verb))).as(error()).isEqualTo(Exit.CONFIG);
        assertThat(error()).as("says what it needs").contains("administrator's token");
    }

    /** Harm guarded: the project without a conversation gets a room made for it. */
    @Test
    void theDefaultProjectHasNoRoom() throws IOException {
        gate();
        final String[] args = verb("keep-room");
        args[2] = Lifecycle.DEFAULT_PROJECT;
        assertThat(run(TOKEN_INPUT, args)).as(error()).isEqualTo(Exit.CONFIG);
        assertThat(error()).as("says why").contains("no conversation");
    }

    /** Harm guarded: a list mistyped by the helper drops or invites the wrong account. */
    @Test
    void aPersonWhoCannotBeALoginIsRefusedBeforeAnything() throws IOException {
        gate();
        for (final String persons : List.of("porelo", "alice,", "porelo-x", "a.b", "Alice")) {
            assertThat(run(TOKEN_INPUT, "keep-room", "--project", "demo", "--persons", persons))
                    .as(persons)
                    .isEqualTo(Exit.CONFIG);
            assertThat(error()).as("%s: why", persons).contains("a login must begin");
            err.reset();
        }
    }

    /** Harm guarded: an alias under a name no project has reaches the homeserver. */
    @Test
    void aNameNoProjectCanHaveIsRefused() throws IOException {
        gate();
        assertThat(run(TOKEN_INPUT, "drop-room", "--project", "../other"))
                .as(error())
                .isEqualTo(Exit.CONFIG);
        assertThat(error()).as("says why").contains("is no project's name");
    }

    /** Harm guarded: a usage mistake is taken for an empty list of persons. */
    @Test
    void aMissingListIsAUsageError() {
        assertThat(run(TOKEN_INPUT, "keep-room", "--project", "demo"))
                .as(error())
                .isEqualTo(Exit.USAGE);
    }

    /**
     * Harm guarded: a project with more persons than a fixed count can never have its room kept.
     */
    @Test
    void aListOfThousandsReachesTheCredentialCheck() throws IOException {
        gate();
        final String list =
                java.util.stream.IntStream.rangeClosed(1, 3_000)
                        .mapToObj(i -> "host" + i)
                        .collect(java.util.stream.Collectors.joining(","));
        assertThat(run("{\"secrets\":{}}", "keep-room", "--project", "demo", "--persons", list))
                .as("a long list is no usage error: %s", error())
                .isEqualTo(Exit.CONFIG);
        assertThat(error())
                .as("the list was accepted before credential validation")
                .contains("administrator's token");
    }

    /** Harm guarded: the helper reads another answer than the contracted one, keys in order. */
    @Test
    void theAnswersArePrintedWithTheirContractedKeys() {
        assertThat(
                        KeepRoom.json(
                                        new KeepRoomService.Kept(
                                                "#porelo-demo:example.org",
                                                "!r:example.org",
                                                true,
                                                List.of("@ada:example.org"),
                                                List.of("@bob:example.org")))
                                .toString())
                .isEqualTo(
                        "{\"room\":\"#porelo-demo:example.org\",\"conversation\":\"!r:example.org\","
                                + "\"created_room\":true,\"invited\":[\"@ada:example.org\"],"
                                + "\"removed\":[\"@bob:example.org\"]}");
        assertThat(
                        KeepRoom.json(
                                        new KeepRoomService.Dropped(
                                                "#porelo-demo:example.org", false, List.of()))
                                .toString())
                .isEqualTo(
                        "{\"room\":\"#porelo-demo:example.org\",\"deleted\":false,\"removed\":[]}");
    }
}
