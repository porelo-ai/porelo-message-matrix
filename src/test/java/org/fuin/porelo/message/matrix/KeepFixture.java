package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/** Backup and restore fixtures with an isolated database and stand-in unit. */
abstract class KeepFixture {

    @TempDir Path dir;

    KeepTest.StandIn unit;

    ByteArrayOutputStream stderr;

    @BeforeEach
    void setUp() {
        unit = new KeepTest.StandIn();
        stderr = new ByteArrayOutputStream();
    }

    /** The places as the environment of {@code KeepTest} names them. */
    final KeepService.Places places =
            new KeepService.Places() {
                @Override
                public Path home() {
                    return KeepFixture.this.home();
                }

                @Override
                public Path backups() {
                    return KeepFixture.this.backups();
                }

                @Override
                public Path state() {
                    return KeepFixture.this.state();
                }
            };

    Path home() {
        return dir.resolve("config/porelo/matrix");
    }

    Path backups() {
        return dir.resolve("state/porelo/matrix/backups");
    }

    Path state() {
        return dir.resolve("state/porelo/transports/matrix");
    }

    Path conf() {
        return home().resolve("homeserver.conf");
    }

    KeepService service(final Unit unit) {
        return new KeepService(
                unit,
                places,
                () -> new Progress(new PrintStream(stderr, true, StandardCharsets.UTF_8)));
    }

    KeepService.Backup backup(final Path into, final Unit unit, final Duration wait)
            throws Failure {
        return backup(into, unit, wait, Keep.lockWait());
    }

    KeepService.Backup backup(
            final Path into, final Unit unit, final Duration wait, final Duration lockWait)
            throws Failure {
        return service(unit).backup(new KeepService.BackupRequest(into, wait, lockWait));
    }

    KeepService.Restored restore(final Path from, final Unit unit) throws Failure {
        return service(unit).restore(new KeepService.RestoreRequest(from));
    }

    /** A copy as backup writes one: a whole backup, the settings, a position. */
    Path copy(final String port) throws IOException {
        final Path copy = Files.createDirectories(dir.resolve("copy"));
        Files.createDirectories(copy.resolve("database/meta"));
        Files.writeString(copy.resolve("database/meta/3"), "meta");
        Files.createDirectories(copy.resolve("database/private/3"));
        Files.writeString(copy.resolve("database/private/3/CURRENT"), "x");
        Files.writeString(
                copy.resolve("homeserver.conf"),
                "PORELO_MATRIX_PORT=" + port + "\n",
                StandardCharsets.UTF_8);
        Files.createDirectories(copy.resolve("positions"));
        Files.writeString(copy.resolve("positions/abc.since"), "s1\n!room:localhost\n");
        return copy;
    }

    void assertNothingMade() {
        assertThat(backups()).as("no backups copied in").doesNotExist();
        assertThat(state().resolve("abc.since")).as("no position copied in").doesNotExist();
        assertThat(state().resolve(Keep.MARKER)).as("no marker").doesNotExist();
        assertThat(unit.database).as("no database made").isFalse();
    }

    /** As the homeserver does: each signal's snapshot in turn, its mark written last. */
    class Snapshotting extends KeepTest.StandIn {

        long last;

        Snapshotting(final long last) {
            this.last = last;
            active = true;
        }

        @Override
        public void signalBackup() throws Failure {
            signals++;
            last++;
            try {
                Files.createDirectories(backups().resolve("private/" + last));
                Files.writeString(backups().resolve("private/" + last + "/CURRENT"), "database");
                Files.writeString(backups().resolve("meta/" + last), "snapshot");
            } catch (final IOException failure) {
                throw new Failure(Exit.CONFIG, "cannot make the test snapshot", failure);
            }
        }
    }
}
