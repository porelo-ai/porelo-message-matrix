package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code clear --project} forgets the relay's poll position. Harm guarded: Porelo polls the relay
 * on its own schedule, and clears without stopping it; a poll in its long sync while the position
 * is deleted writes it back afterwards, and the project set up again then ends every poll with 78.
 */
class PollPositionsTest {

    /** A key as a poll makes it: the SHA-256 of its homeserver and account, in lower-case hex. */
    private static final String KEY = PositionStore.sha256("http://x\n@porelo-relay-demo:x");

    private static final String RELAY = "@porelo-relay-demo:x";

    @TempDir Path state;

    @Test
    @DisplayName("While a poll holds the relay, its position is kept, and said why")
    void keptWhileAPollHoldsIt() throws Exception {
        Files.writeString(state.resolve(KEY + ".since"), "s1");
        Files.createFile(state.resolve(KEY + ".lock"));
        final Process poll = holdLock(state.resolve(KEY + ".lock"));
        final ClearReport report = new ClearReport();
        try {
            PollPositions.forgetPosition(state, KEY, RELAY, report, Duration.ofSeconds(2));
        } finally {
            poll.getOutputStream().close();
            poll.waitFor();
        }

        assertThat(state.resolve(KEY + ".since")).as("the position").exists();
        assertThat(report.answer().removed()).as("what was removed").isEmpty();
        assertThat(report.answer().kept().getFirst().why()).as("why it was kept").contains("poll");
    }

    @Test
    @DisplayName("Once no poll holds it, the position and its lock are forgotten")
    void forgottenWhenNoPollHoldsIt() throws Exception {
        Files.writeString(state.resolve(KEY + ".since"), "s1");
        Files.createFile(state.resolve(KEY + ".lock"));
        final ClearReport report = new ClearReport();

        PollPositions.forgetPosition(state, KEY, RELAY, report, Duration.ofSeconds(2));

        assertThat(state.resolve(KEY + ".since")).as("the position").doesNotExist();
        assertThat(state.resolve(KEY + ".lock")).as("its lock").doesNotExist();
        assertThat(report.answer().removed().getFirst())
                .as("what was removed")
                .isEqualTo("the poll position of " + RELAY);
    }

    /** Harm guarded: a crafted key reaches beyond the state directory and deletes a file there. */
    @Test
    @DisplayName("A key that climbs out of the state directory is refused, and nothing is deleted")
    void aKeyThatClimbsOutIsRefused() throws Exception {
        final Path inner = Files.createDirectory(state.resolve("state"));
        Files.writeString(state.resolve("x.since"), "s1");
        Files.createFile(state.resolve("x.lock"));

        assertThatThrownBy(
                        () ->
                                PollPositions.forgetPosition(
                                        inner, "../x", RELAY, new ClearReport(), Duration.ZERO))
                .as("forgetting the position ../x")
                .isInstanceOf(Failure.class);
        assertThat(state.resolve("x.since")).as("the file beside the state directory").exists();
        assertThat(state.resolve("x.lock")).as("the lock beside the state directory").exists();
    }

    /** Harm guarded: a key no poll makes names a file the transport never wrote. */
    @Test
    @DisplayName("A key that is not 64 lower-case hex digits is refused, and nothing is deleted")
    void aKeyNoPollMakesIsRefused() throws Exception {
        final String upper = KEY.toUpperCase(Locale.ROOT);
        Files.writeString(state.resolve(upper + ".since"), "s1");

        assertThatThrownBy(
                        () ->
                                PollPositions.forgetPosition(
                                        state, upper, RELAY, new ClearReport(), Duration.ZERO))
                .as("forgetting a position under a key in upper-case hex")
                .isInstanceOf(Failure.class);
        assertThat(state.resolve(upper + ".since")).as("the file under that key").exists();
    }

    /** Harm guarded: a relative state directory deletes in whatever directory the process is in. */
    @Test
    @DisplayName("A state directory that is not absolute is refused")
    void aRelativeStateDirectoryIsRefused() {
        assertThatThrownBy(
                        () ->
                                PollPositions.forgetPosition(
                                        Path.of("state"),
                                        KEY,
                                        RELAY,
                                        new ClearReport(),
                                        Duration.ZERO))
                .as("forgetting a position in the relative directory state")
                .isInstanceOf(Failure.class);
    }

    private ClearReport forgetUnlessStillIn(final String... joined) throws Failure {
        return forgetUnlessStillIn(Duration.ofSeconds(20), joined);
    }

    private ClearReport forgetUnlessStillIn(final Duration wait, final String... joined)
            throws Failure {
        final ClearReport report = new ClearReport();
        PollPositions.forgetPosition(
                state,
                KEY,
                RELAY,
                report,
                wait,
                position -> position.takenOnlyInRoomsOutside(List.of(joined)));
        return report;
    }

    /** What setup's check reports while a poll of the relay holds its lock throughout. */
    private ClearReport forgetUnlessStillInWhileAPollRuns(final String... joined) throws Exception {
        Files.createFile(state.resolve(KEY + ".lock"));
        final Process poll = holdLock(state.resolve(KEY + ".lock"));
        try {
            return forgetUnlessStillIn(Duration.ofSeconds(2), joined);
        } finally {
            poll.getOutputStream().close();
            poll.waitFor();
        }
    }

    /**
     * Harm guarded: Porelo polls the relay with no pause between long syncs, so a setup that waits
     * for the lock with nothing to forget ends 75, and a task started beside another is not made.
     */
    @Test
    void aPositionInARoomTheRelayIsStillInIsKeptWithoutWaitingForAPoll() throws Exception {
        Files.writeString(state.resolve(KEY + ".since"), "s1\n!old:x\n");

        final ClearReport report = forgetUnlessStillInWhileAPollRuns("!old:x");

        assertThat(report.answer().kept())
                .as("nothing kept, so setup does not wait for the poll and end 75")
                .isEmpty();
        assertThat(state.resolve(KEY + ".since")).as("the position").hasContent("s1\n!old:x");
    }

    /**
     * Harm guarded: a poll still running may write a position from rooms it read before the relay
     * left them; a setup that did not wait for it leaves that position, and every later poll ends
     * 78.
     */
    @Test
    void noPositionYetWaitsForTheRunningPoll() throws Exception {
        final ClearReport report = forgetUnlessStillInWhileAPollRuns("!new:x");

        assertThat(report.answer().kept().getFirst().why())
                .as("why setup must run again")
                .contains("poll");
    }

    /** Harm guarded: a position that cannot be read is skipped without a word, and setup ends 0. */
    @Test
    void aPositionThatCannotBeReadIsKeptAndSaidWhy() throws Exception {
        Files.createDirectory(state.resolve(KEY + ".since"));

        final ClearReport report = forgetUnlessStillIn(Duration.ofSeconds(2), "!new:x");

        assertThat(report.answer().kept().getFirst().what())
                .as("what was kept")
                .isEqualTo("the poll position of " + RELAY);
    }

    /** Harm guarded: a position forgotten for a room joined beside, so all is handed over again. */
    @Test
    void aPositionInARoomTheRelayIsStillInIsKept() throws Exception {
        Files.writeString(state.resolve(KEY + ".since"), "s1\n!old:x\n");

        forgetUnlessStillIn("!old:x", "!new:x");

        assertThat(state.resolve(KEY + ".since")).as("the position").hasContent("s1\n!old:x");
    }

    /** Harm guarded: a position only in rooms left stays, and every later poll refuses it. */
    @Test
    void aPositionOnlyInRoomsLeftIsForgotten() throws Exception {
        Files.writeString(state.resolve(KEY + ".since"), "s1\n!old:x\n");

        forgetUnlessStillIn("!new:x");

        assertThat(state.resolve(KEY + ".since")).as("the position").doesNotExist();
    }

    /**
     * Harm guarded: a position saved while a second setup waited for the lock is forgotten on what
     * was read before, and what that poll delivered is handed over twice.
     */
    @Test
    void whatIsAskedIsThePositionFoundUnderTheLock() throws Exception {
        Files.writeString(state.resolve(KEY + ".since"), "s1\n!old:x\n");
        Files.createFile(state.resolve(KEY + ".lock"));
        final Process poll = holdLock(state.resolve(KEY + ".lock"));
        final Thread setup =
                new Thread(
                        () -> {
                            try {
                                forgetUnlessStillIn("!new:x");
                            } catch (final Failure failure) {
                                throw new IllegalStateException(failure);
                            }
                        });
        setup.start();
        awaitWaitingForTheLock(setup);
        Files.writeString(state.resolve(KEY + ".since"), "s2\n!new:x\n");
        poll.getOutputStream().close();
        poll.waitFor();
        setup.join();

        assertThat(state.resolve(KEY + ".since")).as("the newer position").hasContent("s2\n!new:x");
    }

    /**
     * Until setup sleeps between tries of the lock, so it read the position before the poll saves.
     */
    private static void awaitWaitingForTheLock(final Thread setup) throws InterruptedException {
        final long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (setup.getState() != Thread.State.TIMED_WAITING) {
            assertThat(System.nanoTime() < deadline && setup.isAlive())
                    .as("setup waits for the lock")
                    .isTrue();
            Thread.sleep(10);
        }
    }

    /** A poll of the relay in a process of its own, holding the lock as long as it runs. */
    private static Process holdLock(final Path lock) throws Exception {
        final Process holder =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                LockHolder.class.getName(),
                                lock.toString())
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
        final BufferedReader said =
                new BufferedReader(
                        new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8));
        assertThat(said.readLine()).as("the poll").isEqualTo("held");
        return holder;
    }
}
