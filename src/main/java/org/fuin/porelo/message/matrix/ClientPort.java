package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/**
 * Which loopback port the installation holds for this account alone. The system manager listens on
 * it as uid 0 and hands each connection to a proxy running as the port's person, so a token goes
 * there only when that person is the caller.
 */
final class ClientPort {

    private static final Path UNITS = Path.of("/etc/systemd/system");

    private static final String INSTANCE = "porelo-matrix-client@";

    private static final String DROP_INS = ".socket.d";

    private static final String FILE = "porelo-host.conf";

    private static final Set<PosixFilePermission> OTHERS_WRITE =
            Set.of(PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE);

    private final Path units;

    private final String account;

    private final int owner;

    /**
     * The port the drop-in under {@code units} names for {@code account}, believed only from files
     * of uid {@code owner}: 0 but in a test, which can make no file of root's.
     */
    ClientPort(final Path units, final String account, final int owner) {
        this.units = units;
        this.account = account;
        this.owner = owner;
    }

    /** The process's own account's, never that of a login it was told. */
    static ClientPort own() {
        return new ClientPort(UNITS, System.getProperty("user.name"), 0);
    }

    /**
     * Whether {@code port} is this account's and nobody else's; without a drop-in to believe, none
     * is. A drop-in outlives its stopped socket, whose port another person's may have taken since,
     * so a port two of them name is nobody's.
     */
    boolean is(final int port) {
        // The gate's own rule for a host login; it also keeps the name one path element.
        if (!GateRules.login(account)) {
            return false;
        }
        final Path own = units.resolve(INSTANCE + account + DROP_INS);
        try {
            return believed(own) && names(own, port) && !anotherNames(own, port);
        } catch (final IOException | DirectoryIteratorException ex) {
            return false;
        }
    }

    private boolean believed(final Path dir) throws IOException {
        final Path file = dir.resolve(FILE);
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                && onlyTheOwnerWrites(file)
                && onlyTheOwnerWrites(dir);
    }

    private static boolean names(final Path dir, final int port) throws IOException {
        return Files.readAllLines(dir.resolve(FILE), StandardCharsets.UTF_8)
                .contains("ListenStream=127.0.0.1:" + port);
    }

    private boolean anotherNames(final Path own, final int port) throws IOException {
        try (DirectoryStream<Path> dirs =
                Files.newDirectoryStream(units, INSTANCE + "*" + DROP_INS)) {
            for (final Path dir : dirs) {
                // One that cannot be read fails the check: it may name the port too.
                if (!dir.equals(own) && !Files.notExists(dir.resolve(FILE)) && names(dir, port)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean onlyTheOwnerWrites(final Path path) throws IOException {
        return !Files.isSymbolicLink(path)
                && Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).stream()
                        .noneMatch(OTHERS_WRITE::contains)
                && Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS).equals(owner);
    }
}
