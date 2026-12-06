package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Writes a file whole or not at all, so a reader never sees half of it. */
final class AtomicFiles {

    private AtomicFiles() {}

    /**
     * Writes {@code bytes} to a temporary file in {@code dir}, then renames it over {@code target};
     * {@code dir} must lie on the target's file system.
     */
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
}
