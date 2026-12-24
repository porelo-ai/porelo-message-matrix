package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm guarded: a port held by root is taken for the caller's own, and the token goes to a process
 * of another person.
 */
class ClientPortTest {

    private static final String LINE = "ListenStream=127.0.0.1:8008";

    @TempDir private Path units;

    /** {@code account}'s drop-in with these lines, believed from files of this test's own uid. */
    static ClientPort dropIn(final Path units, final String account, final String... lines)
            throws Exception {
        final Path file = file(units, account);
        Files.createDirectories(file.getParent());
        Files.setPosixFilePermissions(
                file.getParent(), PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.writeString(file, "[Socket]\n" + String.join("\n", lines) + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        return of(units, account);
    }

    static ClientPort of(final Path units, final String account) throws Exception {
        return new ClientPort(units, account, (int) Listener.ownUid(Path.of("/proc/self/status")));
    }

    private static Path file(final Path units, final String account) {
        return units.resolve("porelo-matrix-client@" + account + ".socket.d/porelo-host.conf");
    }

    @Test
    void theCallersOwnPortIsFound() throws Exception {
        final ClientPort port = dropIn(units, "ann", LINE, "ListenStream=[::1]:8008");

        assertThat(port.is(8008)).as("the port the drop-in names").isTrue();
        assertThat(port.is(800)).as("another port").isFalse();
        assertThat(of(units, "bob").is(8008)).as("ann's port asked for by bob").isFalse();
    }

    @Test
    void aLineOfAnotherFormNamesNoPort() throws Exception {
        assertThat(dropIn(units, "ann", "ListenStream=[::1]:8008").is(8008))
                .as("a line for [::1] alone")
                .isFalse();
        assertThat(dropIn(units, "ann", "#" + LINE).is(8008)).as("a comment").isFalse();
    }

    @Test
    void aFileSomebodyElseCouldHaveWrittenIsNotBelieved() throws Exception {
        final ClientPort port = dropIn(units, "ann", LINE);
        final Path file = file(units, "ann");

        assertThat(new ClientPort(units, "ann", 0).is(8008))
                .as("a file that is not uid 0's")
                .isFalse();
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw-r--"));
        assertThat(port.is(8008)).as("a file its group may write").isFalse();
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        Files.setPosixFilePermissions(
                file.getParent(), PosixFilePermissions.fromString("rwxr-xrwx"));
        assertThat(port.is(8008)).as("a directory others may write").isFalse();
        Files.setPosixFilePermissions(
                file.getParent(), PosixFilePermissions.fromString("rwxr-xr-x"));
        assertThat(port.is(8008)).as("the file as the installation writes it").isTrue();
        Files.move(file, units.resolve("elsewhere"));
        Files.createSymbolicLink(file, units.resolve("elsewhere"));
        assertThat(port.is(8008)).as("a link").isFalse();
    }

    /** A stopped socket leaves its drop-in, and another person's socket may take the port. */
    @Test
    void aPortTwoPersonsDropInsNameIsNobodys() throws Exception {
        final ClientPort anns = dropIn(units, "ann", LINE);
        final ClientPort bobs = dropIn(units, "bob", LINE);

        assertThat(anns.is(8008)).as("ann's, though bob's socket may hold it").isFalse();
        assertThat(bobs.is(8008)).as("bob's, though ann's socket may hold it").isFalse();
    }

    /** Another person's drop-in that cannot be read may name the port as well. */
    @Test
    void aPortIsNobodysWhileAnotherDropInCannotBeRead() throws Exception {
        final ClientPort anns = dropIn(units, "ann", LINE);
        dropIn(units, "bob", LINE);
        final Path bobs = file(units, "bob").getParent();
        Files.setPosixFilePermissions(bobs, PosixFilePermissions.fromString("---------"));
        try {
            assertThat(anns.is(8008)).as("ann's, with bob's drop-in closed to her").isFalse();
        } finally {
            Files.setPosixFilePermissions(bobs, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    @Test
    void aNameThatIsNoLoginHasNoPort() throws Exception {
        Files.createDirectories(units.resolve("porelo-matrix-client@x"));
        dropIn(units, "ann", LINE);
        Files.move(file(units, "ann").getParent(), units.resolve("other.socket.d"));

        assertThat(of(units, "x/../other").is(8008))
                .as("a name that would lead to a file elsewhere")
                .isFalse();
    }
}
