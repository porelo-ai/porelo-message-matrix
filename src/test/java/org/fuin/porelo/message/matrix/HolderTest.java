package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The homeserver's hold follows the rooms it keeps: a room kept while nothing holds lets a removal
 * take the homeserver and its conversations away; a hold kept at zero keeps a removal out for
 * nothing.
 */
class HolderTest {

    @TempDir Path dir;

    private final ByteArrayOutputStream said = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(said, true, StandardCharsets.UTF_8);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-13T08:00:00Z"), ZoneOffset.UTC);

    private static int exclusiveTry(final Path lock) throws Exception {
        final Process p =
                new ProcessBuilder("flock", "-x", "-n", lock.toString(), "echo", "marker")
                        .redirectErrorStream(true)
                        .start();
        p.getInputStream().readAllBytes();
        assertThat(p.waitFor(30, TimeUnit.SECONDS)).as("flock ends").isTrue();
        return p.exitValue();
    }

    private List<String> records() throws Exception {
        try (Stream<Path> files = Files.list(dir.resolve("matrix.d"))) {
            return files.map(
                            f -> {
                                try {
                                    return Files.readString(f);
                                } catch (final java.io.IOException ex) {
                                    throw new java.io.UncheckedIOException(ex);
                                }
                            })
                    .toList();
        }
    }

    private Path installed() throws Exception {
        Files.createDirectory(dir.resolve("matrix.d"));
        return Files.createFile(dir.resolve("matrix.lock"));
    }

    @Test
    @DisplayName(
            "A first room takes the lock and writes the record; more rewrite it; none lets both go")
    void theHoldFollowsTheRooms() throws Exception {
        final Path lock = installed();
        try (Holder holder = new Holder(lock, clock, err)) {
            holder.count(0);
            assertThat(holder.holds()).as("no room, no hold").isFalse();
            assertThat(exclusiveTry(lock)).isZero();

            holder.count(1);
            assertThat(holder.holds()).isTrue();
            assertThat(exclusiveTry(lock))
                    .as("a removal is kept out while a room is kept")
                    .isEqualTo(1);
            assertThat(records())
                    .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                    .contains("\"why\":\"keeps 1 conversation room\"");

            holder.count(3);
            assertThat(records())
                    .as("one record, rewritten")
                    .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                    .contains("\"why\":\"keeps 3 conversation rooms\"");
            assertThat(exclusiveTry(lock)).isEqualTo(1);

            holder.count(0);
            assertThat(holder.holds()).isFalse();
            assertThat(records()).as("let go, no record stays").isEmpty();
            assertThat(exclusiveTry(lock)).as("a removal may go on").isZero();
        }
    }

    @Test
    @DisplayName(
            "Without the feature installed, rooms are counted and nothing is held, and it is said")
    void notInstalledHoldsNothing() throws Exception {
        try (Holder holder = new Holder(dir.resolve("matrix.lock"), clock, err)) {
            holder.count(2);

            assertThat(holder.holds()).isFalse();
            assertThat(said.toString(StandardCharsets.UTF_8)).contains("matrix is not installed");
            assertThat(dir.resolve("matrix.lock"))
                    .as("a holder never makes a feature")
                    .doesNotExist();
        }
    }

    @Test
    @DisplayName("A provisional hold keeps a removal out until a count of zero, never on its own")
    void aProvisionalHoldLastsUntilACountedZero() throws Exception {
        final Path lock = installed();
        try (Holder holder = new Holder(lock, clock, err)) {
            holder.provisional();
            assertThat(exclusiveTry(lock)).as("held before anything was counted").isEqualTo(1);
            assertThat(records())
                    .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                    .contains("\"why\":\"keeps conversation rooms not counted yet\"");

            holder.count(2);
            holder.provisional();
            assertThat(records())
                    .as("a hold already counted stays counted")
                    .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                    .contains("\"why\":\"keeps 2 conversation rooms\"");

            holder.count(0);
            assertThat(exclusiveTry(lock)).isZero();
        }
    }

    @Test
    @DisplayName("A record that cannot be written leaves the lock held, and says so")
    void aRecordThatCannotBeWrittenKeepsTheHold() throws Exception {
        final Path lock = Files.createFile(dir.resolve("matrix.lock"));
        try (Holder holder = new Holder(lock, clock, err)) {
            holder.count(1);

            assertThat(holder.holds())
                    .as("the lock is the truth, the record only explains it")
                    .isTrue();
            assertThat(exclusiveTry(lock)).isEqualTo(1);
            assertThat(said.toString(StandardCharsets.UTF_8)).contains("cannot write the record");
        }
        assertThat(exclusiveTry(lock)).isZero();
    }

    /** Harm guarded: a count after the shutdown hook leaves a record no process stands behind. */
    @Test
    @DisplayName("After close a count holds nothing and writes no record")
    void aCountAfterCloseHoldsNothing() throws Exception {
        final Path lock = installed();
        final Holder holder = new Holder(lock, clock, err);
        holder.close();

        holder.count(1);

        assertThat(holder.holds()).isFalse();
        assertThat(exclusiveTry(lock)).isZero();
        try (var records = Files.list(lock.resolveSibling("matrix.d"))) {
            assertThat(records).as("no record behind a closed holder").isEmpty();
        }
    }

    @Test
    @DisplayName("While a removal runs, the hold waits for the next count instead of blocking")
    void aRemovalRunningIsNotWaitedFor() throws Exception {
        final Path lock = installed();
        final Path ready = dir.resolve("ready");
        final Process removal =
                new ProcessBuilder(
                                "flock",
                                "-x",
                                lock.toString(),
                                "sh",
                                "-c",
                                "touch \"$0\" && sleep 30",
                                ready.toString())
                        .start();
        try (Holder holder = new Holder(lock, clock, err)) {
            final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!Files.exists(ready) && System.nanoTime() < until) {
                Thread.sleep(20);
            }
            holder.count(1);
            assertThat(holder.holds()).isFalse();
            assertThat(said.toString(StandardCharsets.UTF_8)).contains("matrix is being taken out");

            // Every process of the test removal, its children too, holds the inherited lock.
            final List<ProcessHandle> all =
                    Stream.concat(removal.descendants(), Stream.of(removal.toHandle())).toList();
            all.forEach(ProcessHandle::destroy);
            for (final ProcessHandle process : all) {
                process.onExit().get(10, TimeUnit.SECONDS);
            }
            holder.count(1);
            assertThat(holder.holds())
                    .as("held at the next count once the removal is gone")
                    .isTrue();
        } finally {
            removal.descendants().forEach(ProcessHandle::destroy);
            removal.destroy();
        }
    }
}
