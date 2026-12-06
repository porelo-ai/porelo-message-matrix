package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Writes a file whole or not at all, so a reader never sees half of it. */
final class AtomicFiles {

    private AtomicFiles() {}

    /**
     * Writes {@code bytes} to a temporary file in {@code dir}, then renames it over {@code target};
     * {@code dir} must lie on the target's file system. A write that fails on input or output
     * leaves no temporary file behind; one name is written by one writer at a time.
     */
    static void writeAtomically(final Path target, final byte[] bytes, final Path dir)
            throws Failure {
        final Path temporary = dir.resolve("." + target.getFileName() + ".part");
        try {
            Files.write(temporary, bytes);
            Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (final AtomicMoveNotSupportedException ex) {
            throw removing(
                    temporary,
                    new Failure(
                            Exit.CONFIG,
                            dir + " cannot rename atomically, so a half file could be read",
                            ex));
        } catch (final IOException ex) {
            throw removing(
                    temporary,
                    new Failure(
                            Exit.TEMPORARY, "cannot write " + target + ": " + ex.getMessage(), ex));
        }
    }

    /**
     * Removes what a failed write left under the temporary name, since no later write of a
     * message's unique name would; only a regular file, never a directory or link somebody placed
     * there. A removal that fails is added to {@code failure}, which stays the reason.
     */
    private static Failure removing(final Path temporary, final Failure failure) {
        try {
            if (Files.isRegularFile(temporary, LinkOption.NOFOLLOW_LINKS)) {
                Files.delete(temporary);
            }
        } catch (final IOException ex) {
            failure.addSuppressed(ex);
        }
        return failure;
    }
}
