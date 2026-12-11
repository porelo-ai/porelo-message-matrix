package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Forgets poll positions only when their account lock permits it. */
final class PollPositions {

    private PollPositions() {}

    /** How long {@code clear} waits for the relay's poll to end: its long sync and a margin. */
    static final Duration POLL_WAIT = Duration.ofSeconds(45);

    static final Duration LOCK_CHECK = Duration.ofMillis(250);

    /** A key as {@link PositionStore#key} makes it, which names no file outside its directory. */
    private static final Pattern KEY = Pattern.compile("[0-9a-f]{64}");

    /** How long {@code clear} waits for the relay's poll to end. */
    static Duration pollWait() {
        return PollService.outlastingASync(Limits.services(POLL_WAIT));
    }

    /**
     * Forgets the relay's poll position and its lock, holding the lock the poll takes: a poll still
     * in its long sync would otherwise write the position back once it answers. It waits for such a
     * poll to end, and past the wait keeps the position and says why.
     */
    static void forgetPosition(
            final Path stateDir,
            final String key,
            final String relay,
            final ClearReport report,
            final Duration wait)
            throws Failure {
        forgetPosition(stateDir, key, relay, report, wait, position -> true);
    }

    /**
     * As {@link #forgetPosition(Path, String, String, ClearReport, Duration)}, for a position
     * {@code forgettable} says goes, asked of it under the lock: a poll that ended during the wait
     * may have saved another. A position it keeps as read without the lock does not wait for a
     * poll. A key no poll makes, or a state directory that is not absolute, is refused before any
     * file is touched.
     */
    static void forgetPosition(
            final Path stateDir,
            final String key,
            final String relay,
            final ClearReport report,
            final Duration wait,
            final Predicate<PositionStore.Position> forgettable)
            throws Failure {
        if (!stateDir.isAbsolute()) {
            throw new Failure(Exit.CONFIG, "the state directory " + stateDir + " is not absolute");
        }
        if (!KEY.matcher(key).matches()) {
            throw new Failure(
                    Exit.CONFIG,
                    "'" + key + "' is not a poll position's key of 64 lower-case hex digits");
        }
        final Path lockFile = stateDir.resolve(key + ".lock");
        if (!Files.exists(lockFile) && !Files.exists(stateDir.resolve(key + ".since"))) {
            return;
        }
        if (!mayForget(stateDir.resolve(key + ".since"), forgettable)) {
            return;
        }
        try (FileChannel channel =
                FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            final FileLock held = awaitLock(channel, wait);
            if (held == null) {
                report.kept(
                        "the poll position of " + relay,
                        "a poll of it was still running after "
                                + wait.toSeconds()
                                + " s; clear again once it has ended");
                return;
            }
            try (held) {
                if (!forgettable.test(
                        PositionStore.readPosition(stateDir.resolve(key + ".since")))) {
                    return;
                }
                if (Files.deleteIfExists(stateDir.resolve(key + ".since"))) {
                    report.removed("the poll position of " + relay);
                }
                Files.deleteIfExists(lockFile);
            }
        } catch (final IOException | Failure ex) {
            report.kept("the poll position of " + relay, ex.getMessage());
        }
    }

    /**
     * Whether the position, read without the lock, may go: {@code poll} replaces it in one atomic
     * move, so the read is whole. Only a position naming its rooms says that nothing goes; without
     * them, a poll still running may yet save one from rooms it read before. A read that fails is
     * asked again under the lock, which reports it.
     */
    static boolean mayForget(
            final Path position, final Predicate<PositionStore.Position> forgettable) {
        try {
            final PositionStore.Position read = PositionStore.readPosition(position);
            return read.rooms().isEmpty() || forgettable.test(read);
        } catch (final Failure ex) {
            return true;
        }
    }

    static @Nullable FileLock awaitLock(final FileChannel channel, final Duration wait)
            throws IOException {
        final Instant deadline = Instant.now().plus(wait);
        while (true) {
            try {
                final FileLock lock = channel.tryLock();
                if (lock != null) {
                    return lock;
                }
            } catch (final OverlappingFileLockException ex) {
                // A poll in this process holds it: waited for like any other.
            }
            if (!Instant.now().isBefore(deadline)) {
                return null;
            }
            try {
                Thread.sleep(Limits.polling(LOCK_CHECK));
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }
}
