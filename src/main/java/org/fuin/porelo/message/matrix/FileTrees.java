package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Copies, validates, and removes plain file trees. */
final class FileTrees {

    private FileTrees() {}

    /** A tree copied file by file; the directory it goes into is the account's alone. */
    static void copyTree(final Path from, final Path into) throws IOException {
        Files.createDirectories(
                into,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        copyContents(from, into);
    }

    /** What is in {@code from}, copied into {@code into}; answers what it made at the top. */
    static List<Path> copyContents(final Path from, final Path into) throws IOException {
        final List<Path> top = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(from)) {
            for (final Path source : walk.toList()) {
                if (source.equals(from)) {
                    continue;
                }
                final Path target = into.resolve(from.relativize(source).toString());
                if (Files.isSymbolicLink(source)) {
                    throw new IOException(source + " is a link, which a copy never holds");
                }
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(source, target, LinkOption.NOFOLLOW_LINKS);
                }
                if (from.equals(source.getParent())) {
                    top.add(target);
                }
            }
        }
        return top;
    }

    /** Input from another machine: plain files and directories only, so no copy reaches past it. */
    static void onlyFilesAndDirectories(final Path dir) throws IOException, Failure {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (final Path path : walk.toList()) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new Failure(
                            Exit.CONFIG,
                            path + " is neither a file nor a directory; the copy is refused");
                }
            }
        }
    }

    static boolean empty(final Path dir) throws Failure {
        try (Stream<Path> files = Files.list(dir)) {
            return files.findAny().isEmpty();
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot read " + dir + ": " + ex.getMessage(), ex);
        }
    }

    static void emptyAgain(final Path dir) throws Failure {
        try (Stream<Path> files = Files.list(dir)) {
            for (final Path path : files.toList()) {
                deleteTree(path);
            }
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "the backup failed and left a part of its copy in "
                            + dir
                            + ": "
                            + ex.getMessage(),
                    ex);
        }
    }

    static void deleteTree(final Path tree) throws IOException {
        if (!Files.exists(tree, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(tree)) {
            for (final Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
