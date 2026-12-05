package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Sync positions and chat marks on disk: read, written atomically, and the account's lock file
 * taken without waiting.
 */
final class PositionStore {

    private PositionStore() {}

    /** Notes a chat joined and not yet read, in the poll's state, so it outlives this poll. */
    static void mark(final Path mark, final Path stateDir) throws Failure {
        try {
            Files.createDirectories(mark.getParent());
            writeAtomically(mark, new byte[0], stateDir);
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.TEMPORARY, "cannot note a direct chat joined: " + ex.getMessage(), ex);
        }
    }

    static void writeAtomically(final Path target, final byte[] bytes, final Path dir)
            throws Failure {
        final Path temporary = dir.resolve("." + target.getFileName() + ".part");
        try {
            Files.write(temporary, bytes);
            try {
                Files.move(
                        temporary,
                        target,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (final AtomicMoveNotSupportedException ex) {
                Files.deleteIfExists(temporary);
                throw new Failure(
                        Exit.CONFIG,
                        dir + " cannot rename atomically, so a half file could be read",
                        ex);
            }
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.TEMPORARY, "cannot write " + target + ": " + ex.getMessage(), ex);
        }
    }

    /** Where the last poll stopped, and the rooms the account was in then. */
    record Position(@Nullable String since, List<String> rooms) {

        /**
         * Taken only in rooms an account in {@code joined} has left, so no poll can go on from it.
         */
        boolean takenOnlyInRoomsOutside(final List<String> joined) {
            return !rooms.isEmpty() && rooms.stream().noneMatch(joined::contains);
        }
    }

    /**
     * The first line is the position; each further line a room - absent in a file from before they
     * were kept.
     */
    static Position readPosition(final Path state) throws Failure {
        if (!Files.exists(state)) {
            return new Position(null, List.of());
        }
        try {
            final List<String> lines =
                    Files.readAllLines(state, StandardCharsets.UTF_8).stream()
                            .map(String::strip)
                            .filter(line -> !line.isEmpty())
                            .toList();
            return lines.isEmpty()
                    ? new Position(null, List.of())
                    : new Position(lines.getFirst(), lines.subList(1, lines.size()));
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot read the sync position " + state + ": " + ex.getMessage(),
                    ex);
        }
    }

    static FileLock tryLock(final FileChannel channel) throws IOException, Failure {
        final FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (final OverlappingFileLockException ex) {
            throw new Failure(Exit.TEMPORARY, "another poll for this account is running", ex);
        }
        if (lock == null) {
            throw new Failure(Exit.TEMPORARY, "another poll for this account is running");
        }
        return lock;
    }

    /** What names an account's position and lock: the homeserver and the account, together. */
    static String key(final Config config, final String userId) {
        return sha256(config.homeserver() + "\n" + userId);
    }

    static String sha256(final String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required of every Java platform", ex);
        }
    }
}
