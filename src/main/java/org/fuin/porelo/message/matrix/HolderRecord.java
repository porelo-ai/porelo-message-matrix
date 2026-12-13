package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A holder's record beside a feature's lock file, as Porelo's feature locks define it: who holds
 * and why, in a directory every account writes. The lock is the truth; the record only explains it,
 * so a record that cannot be written leaves the lock held.
 */
final class HolderRecord {

    /** The program's name in every record this transport writes. */
    static final String HOLDER = "porelo-message-transport-matrix";

    private static final int MAX_WHY = 200;
    private static final int MAX_BYTES = 4096;
    private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x1f\\x7f]");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path directory;
    private final String feature;
    private final String user;
    private final long pid;
    private final long start;
    private final String since;

    HolderRecord(
            final Path directory,
            final String feature,
            final String user,
            final long pid,
            final long start,
            final Instant since) {
        this.directory = directory;
        this.feature = feature;
        this.user = user;
        this.pid = pid;
        this.start = start;
        this.since = since.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /** The record of this process for the feature whose lock is {@code lock}. */
    static HolderRecord ofThisProcess(final Path lock, final String feature, final Instant since)
            throws Failure {
        final ProcessHandle self = ProcessHandle.current();
        return new HolderRecord(
                lock.resolveSibling(feature + ".d"),
                feature,
                System.getProperty("user.name"),
                self.pid(),
                startTicks(Path.of("/proc/self/stat")),
                since);
    }

    /** The file this record lies in. */
    Path path() {
        return directory.resolve(user + "-" + pid + "-" + start + ".json");
    }

    /**
     * Writes the record with {@code why} whole, replacing an earlier one of this process by a
     * rename. {@code why} names reasons in general words; it is refused when it could not be read
     * as one line.
     */
    void write(final String why) throws Failure {
        if (why.isEmpty() || why.length() > MAX_WHY || CONTROL.matcher(why).find()) {
            throw new IllegalArgumentException(
                    "a holder's reason is one line of 1 to 200 characters");
        }
        final ObjectNode node = JSON.createObjectNode();
        node.put("version", 1);
        node.put("feature", feature);
        node.put("holder", HOLDER);
        node.put("user", user);
        node.put("pid", pid);
        node.put("start", start);
        node.put("since", since);
        node.put("why", why);
        final byte[] bytes = (node + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("a holder's record is at most 4 KiB");
        }
        // A fresh name created exclusively: in a directory every account writes, a fixed name
        // could be one somebody else placed, a link included.
        final Path temporary =
                directory.resolve(
                        "."
                                + path().getFileName()
                                + "."
                                + HexFormat.of().toHexDigits(RANDOM.nextLong()));
        try {
            try (SeekableByteChannel channel =
                    Files.newByteChannel(
                            temporary,
                            Set.of(
                                    StandardOpenOption.CREATE_NEW,
                                    StandardOpenOption.WRITE,
                                    LinkOption.NOFOLLOW_LINKS),
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rw-r--r--")))) {
                channel.write(ByteBuffer.wrap(bytes));
            }
            // Every account reads the record, whatever the holder's umask.
            Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-r--r--"));
            Files.move(temporary, path(), StandardCopyOption.ATOMIC_MOVE);
        } catch (final IOException ex) {
            try {
                Files.deleteIfExists(temporary);
            } catch (final IOException left) {
                ex.addSuppressed(left);
            }
            throw new Failure(
                    Exit.TEMPORARY,
                    "cannot write the record of the " + feature + " hold: " + ex.getMessage(),
                    ex);
        }
    }

    /** Removes the record; one already gone is no error. */
    void remove() throws Failure {
        try {
            Files.deleteIfExists(path());
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.TEMPORARY,
                    "cannot remove the record of the " + feature + " hold: " + ex.getMessage(),
                    ex);
        }
    }

    /**
     * A process's start time in clock ticks, field 22 of its {@code stat}: counted after the
     * closing parenthesis of its name, which may itself hold spaces and parentheses.
     */
    static long startTicks(final Path stat) throws Failure {
        final String text;
        try {
            text = Files.readString(stat, StandardCharsets.US_ASCII);
        } catch (final IOException ex) {
            throw new Failure(Exit.UNAVAILABLE, "cannot read " + stat + ": " + ex.getMessage(), ex);
        }
        final int close = text.lastIndexOf(')');
        final String[] fields = text.substring(close + 1).trim().split(" +");
        // Field 3 is the first after the name, so field 22 is the 20th from there.
        if (close < 0 || fields.length < 20 || !fields[19].matches("[0-9]{1,19}")) {
            throw new Failure(Exit.UNAVAILABLE, stat + " does not hold a start time");
        }
        return Long.parseLong(fields[19]);
    }
}
