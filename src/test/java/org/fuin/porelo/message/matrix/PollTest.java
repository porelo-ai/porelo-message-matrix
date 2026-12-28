package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code poll}'s entry point: its calling shape and where it keeps its state. What it delivers is
 * held in {@code PollServiceTest}, and against the real homeserver in {@code PollIT}.
 */
class PollTest {

    private static final String TOKEN = "syt_test_token_that_must_never_be_printed";

    private static final String WHOAMI = "{\"user_id\":\"@bob:matrix.test\"}";

    private static final String JOINED = "{\"joined_rooms\":[\"!room:matrix.test\"]}";

    @TempDir private Path dir;

    private FakeHomeserver homeserver;

    private Path inbound;

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    @BeforeEach
    void setUp() throws IOException {
        homeserver = new FakeHomeserver();
        inbound = Files.createDirectories(dir.resolve("inbound"));
    }

    @AfterEach
    void tearDown() {
        homeserver.close();
    }

    private Map<String, String> env() {
        final Map<String, String> env = new HashMap<>();
        env.put(Config.HOMESERVER, homeserver.url());
        env.put(Config.ACCESS_TOKEN, TOKEN);
        env.put("XDG_STATE_HOME", dir.resolve("state").toString());
        return env;
    }

    private int poll(final Map<String, String> env, final String... args) {
        final String[] all = new String[args.length + 1];
        all[0] = "poll";
        System.arraycopy(args, 0, all, 1, args.length);
        return Main.run(
                all,
                env,
                new PrintStream(OutputStream.nullOutputStream()),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
    }

    private int poll() {
        return poll(env(), "--into", inbound.toString());
    }

    private String stderr() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private long filesIn(final Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.count();
        }
    }

    @Test
    @DisplayName("Arguments not in the contract's shape are 64, and nothing is asked")
    void wrongArguments() {
        assertThat(poll(env())).isEqualTo(Exit.USAGE);
        assertThat(poll(env(), "--to", inbound.toString())).isEqualTo(Exit.USAGE);
        assertThat(poll(env(), "--into", dir.resolve("missing").toString())).isEqualTo(Exit.USAGE);
        for (final String[] wrong :
                new String[][] {
                    {"--wait"},
                    {"--wait", "0"},
                    {"--wait", "x"},
                    {"--direct"},
                    {"--persons", "--direct"},
                    {"--persons", "--persons"},
                    {"--wait", "5", "--wait", "5"},
                    {"--later"}
                }) {
            final String[] args = new String[wrong.length + 2];
            args[0] = "--into";
            args[1] = inbound.toString();
            System.arraycopy(wrong, 0, args, 2, wrong.length);
            assertThat(poll(env(), args)).as(String.join(" ", wrong)).isEqualTo(Exit.USAGE);
        }
        assertThat(homeserver.requests()).isEmpty();
    }

    /**
     * Harm guarded: Porelo waits longer where its limits are widened, and a poll refused for that
     * brings no message in any more.
     */
    @ParameterizedTest
    @CsvSource({"1,1", "30,30", "31,30", "60,30", "3000,30", "99999999999,30"})
    @DisplayName("Every whole number of seconds is taken, and the homeserver holds 30 at most")
    void aLongerWaitIsHeldForThirtySeconds(final String asked, final int held) throws Failure {
        assertThat(
                        Poll.request(List.of("--into", inbound.toString(), "--wait", asked), false)
                                .waitSeconds())
                .as("seconds held when asked for %s", asked)
                .isEqualTo(held);
    }

    /**
     * Harm guarded: a relay on the machine's homeserver behind its gate takes another login's task,
     * or a relay's text, for a person's words, since no login says whose own account is a person.
     */
    @Test
    @DisplayName("A poll on the machine's gate with no login is 78, and nothing is asked")
    void aPollOnTheGateNeedsItsLogin() {
        for (final String login : new String[] {null, "", " "}) {
            final Map<String, String> env = env();
            env.put(Config.HOMESERVER, homeserver.url().replace("127.0.0.1", "gate.localhost"));
            if (login != null) {
                env.put(Config.LOGIN, login);
            }

            assertThat(poll(env, "--into", inbound.toString(), "--persons"))
                    .as("the login %s", login)
                    .isEqualTo(Exit.CONFIG);
        }
        assertThat(stderr()).contains("names no login");
        assertThat(homeserver.requests()).isEmpty();
    }

    @Test
    @DisplayName("Without XDG_STATE_HOME or HOME there is nowhere to keep the position: 78")
    void noStateDirectory() {
        homeserver.answer(200, WHOAMI);
        final Map<String, String> env = env();
        env.remove("XDG_STATE_HOME");
        env.remove("HOME");

        assertThat(poll(env, "--into", inbound.toString())).isEqualTo(Exit.CONFIG);
    }

    /** Harm guarded: a message Porelo could not take goes unmentioned, and nobody learns of it. */
    @Test
    @DisplayName("What a poll skipped is said on stderr, in one line, and the poll is 0")
    void skippedIsSaidOnStderr() {
        homeserver
                .answer(200, WHOAMI)
                .answer(200, JOINED)
                .answer(
                        200,
                        "{\"next_batch\":\"s1\",\"rooms\":{\"join\":{\"!room:matrix.test\":{\"timeline\":"
                                + "{\"events\":[{\"type\":\"m.room.encrypted\",\"event_id\":\"$x\","
                                + "\"sender\":\"@eve:matrix.test\",\"content\":{}}]}}}}}");

        assertThat(poll()).as(stderr()).isEqualTo(Exit.OK);
        assertThat(stderr())
                .startsWith("poll: skipped 1 room message(s): an encrypted message")
                .contains("from @eve:matrix.test in !room:matrix.test")
                .hasLineCount(1);
    }

    /** Harm guarded: Porelo reports a poll that went well as failed, for a line on its stderr. */
    @Test
    void aPollThatSucceedsInTheEndSaysNothingOfItsFailedTries() {
        homeserver
                .answer(503, "{}")
                .drop()
                .answer(200, WHOAMI)
                .answer(200, JOINED)
                .answer(200, "{\"next_batch\":\"s1\"}");

        assertThat(poll()).as(stderr()).isEqualTo(Exit.OK);
        assertThat(homeserver.requests()).as("the first read was tried again").hasSize(5);
        assertThat(stderr()).isEmpty();
    }

    /** Harm guarded: a poll that fails for good hides that it was failing before. */
    @Test
    void aPollThatFailsAtLastTellsItsFailedTries() {
        assertThat(poll()).isEqualTo(Exit.TEMPORARY);
        assertThat(homeserver.requests()).hasSize(4);
        assertThat(stderr().lines().toList())
                .as("three failed tries, then the poll's own failure")
                .hasSize(4)
                .first()
                .asString()
                .contains("whoami failed at try 1 after ", "500 M_UNKNOWN: nothing queued");
        assertThat(stderr()).doesNotContain(TOKEN);
    }
}
