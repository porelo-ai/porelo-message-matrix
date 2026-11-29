package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a backup and a restore refuse, and that a refusal or a failed restore leaves the machine as
 * it found it, without the command line. The homeserver is a stand-in here; {@code KeepIT} runs the
 * real one.
 */
class KeepServiceTest {

    @TempDir private Path dir;

    private KeepTest.StandIn unit;

    private ByteArrayOutputStream stderr;

    @BeforeEach
    void setUp() {
        unit = new KeepTest.StandIn();
        stderr = new ByteArrayOutputStream();
    }

    /** The places as the environment of {@code KeepTest} names them. */
    private final KeepService.Places places =
            new KeepService.Places() {
                @Override
                public Path home() {
                    return KeepServiceTest.this.home();
                }

                @Override
                public Path backups() {
                    return KeepServiceTest.this.backups();
                }

                @Override
                public Path state() {
                    return KeepServiceTest.this.state();
                }
            };

    private Path home() {
        return dir.resolve("config/porelo/matrix");
    }

    private Path backups() {
        return dir.resolve("state/porelo/matrix/backups");
    }

    private Path state() {
        return dir.resolve("state/porelo/transports/matrix");
    }

    private Path conf() {
        return home().resolve("homeserver.conf");
    }

    private KeepService service(final Unit unit) {
        return new KeepService(
                unit,
                places,
                () -> new Progress(new PrintStream(stderr, true, StandardCharsets.UTF_8)));
    }

    private KeepService.Backup backup(final Path into, final Unit unit, final Duration wait)
            throws Failure {
        return backup(into, unit, wait, Keep.lockWait());
    }

    private KeepService.Backup backup(
            final Path into, final Unit unit, final Duration wait, final Duration lockWait)
            throws Failure {
        return service(unit).backup(new KeepService.BackupRequest(into, wait, lockWait));
    }

    private KeepService.Restored restore(final Path from, final Unit unit) throws Failure {
        return service(unit).restore(new KeepService.RestoreRequest(from));
    }

    /** A copy as backup writes one: a whole backup, the settings, a position. */
    private Path copy(final String port) throws IOException {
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

    private void assertNothingMade() {
        assertThat(backups()).as("no backups copied in").doesNotExist();
        assertThat(state().resolve("abc.since")).as("no position copied in").doesNotExist();
        assertThat(state().resolve(Keep.MARKER)).as("no marker").doesNotExist();
        assertThat(unit.database).as("no database made").isFalse();
    }

    /** As the homeserver does: each signal's snapshot in turn, its mark written last. */
    private class Snapshotting extends KeepTest.StandIn {

        private long last;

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

    /**
     * Harm guarded: the second snapshot shares the first one's deadline, so announcing the whole
     * wait again would promise time the backup no longer has.
     */
    @Test
    void theSecondSnapshotIsAnnouncedWithTheTimeLeft() throws Exception {
        Files.createDirectories(backups().resolve("meta"));
        Files.createDirectories(conf().getParent());
        Files.writeString(conf(), "PORELO_MATRIX_PORT=8008\n");
        final Path into = Files.createDirectory(dir.resolve("into"));
        final KeepTest.StandIn slowFirst =
                new Snapshotting(0) {
                    @Override
                    public void signalBackup() throws Failure {
                        super.signalBackup();
                        if (signals == 1) {
                            try {
                                // Past a whole second: the time left, rounded up, is a second less.
                                Thread.sleep(1100);
                            } catch (final InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                throw new Failure(Exit.TEMPORARY, "interrupted", ex);
                            }
                        }
                    }
                };

        backup(into, slowFirst, Keep.BACKUP_WAIT);

        final List<Long> limits =
                stderr.toString(StandardCharsets.UTF_8)
                        .lines()
                        .filter(line -> line.startsWith("waiting for the homeserver snapshot"))
                        .map(line -> Long.parseLong(line.replaceFirst(".* of (\\d+)\\)$", "$1")))
                        .toList();
        assertThat(limits).as("the snapshots announced").hasSize(2);
        assertThat(limits.getFirst())
                .as("the first snapshot has the whole wait")
                .isEqualTo(Keep.BACKUP_WAIT.toSeconds());
        // A slow runner may take more than the second slept; only the whole wait again is wrong.
        assertThat(limits.getLast())
                .as("the second snapshot has only what is left")
                .isBetween(Keep.BACKUP_WAIT.toSeconds() - 10, Keep.BACKUP_WAIT.toSeconds() - 1);
    }

    /** Harm guarded: a backup overwrites an existing copy. */
    @Test
    @DisplayName(
            "backup refuses a directory that is not empty, and asks the homeserver for nothing")
    void backupRefusesADirectoryNotEmpty() throws IOException {
        final Path into = Files.createDirectories(dir.resolve("into"));
        Files.writeString(into.resolve("left"), "something");
        unit.active = true;

        assertThatThrownBy(() -> backup(into, unit, Duration.ofSeconds(1)))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG))
                .hasMessageContaining("is not empty");
        assertThat(into.resolve("left")).as("existing data is preserved").hasContent("something");
        assertThat(unit.signals).as("backups asked for").isZero();
    }

    /** Harm guarded: a backup taken where the unit makes none copies nothing and says it did. */
    @Test
    @DisplayName("backup refuses a homeserver whose unit makes no backups, and looks no further")
    void backupRefusesAMissingBackupsDirectory() throws IOException {
        final Path into = Files.createDirectories(dir.resolve("into"));
        unit.active = true;

        assertThatThrownBy(() -> backup(into, unit, Duration.ofSeconds(1)))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG))
                .hasMessageContaining(backups() + " does not exist");
        assertThat(state()).as("no state directory made").doesNotExist();
    }

    @Test
    @DisplayName(
            "backup gives up when no backup appears in time, as a temporary failure, and leaves no"
                    + " half copy")
    void backupWithoutAnAnswerIsTemporary() throws IOException {
        final Path into = Files.createDirectories(dir.resolve("into"));
        Files.createDirectories(backups());
        Files.createDirectories(state());
        Files.writeString(state().resolve("abc.since"), "s1\n");
        unit.active = true;

        assertThatThrownBy(() -> backup(into, unit, Duration.ofMillis(300)))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.TEMPORARY));
        assertThat(unit.signals).as("backups asked for").isEqualTo(1);
        assertThat(into).as("no half copy left to be taken for a whole one").isEmptyDirectory();
    }

    /** Harm guarded: copying a lock would replace the identity shared by live processes. */
    @Test
    void aBackupCopiesPositionsAndReferencesWithoutItsWantedLock() throws Exception {
        final Path state = Files.createDirectories(state());
        Files.writeString(state.resolve(Keep.WANTED), "");
        Files.writeString(state.resolve("abc.since"), "s1\n");
        Files.createDirectories(state.resolve("refs"));
        Files.writeString(state.resolve("refs/event"), "reference");
        Files.createDirectories(backups().resolve("meta"));
        final KeepTest.StandIn answering = new Snapshotting(0);
        answering.active = true;
        final Path into = Files.createDirectory(dir.resolve("into"));

        backup(into, answering, Duration.ofSeconds(1));

        try (var files = Files.list(into.resolve("positions"))) {
            assertThat(files.map(file -> file.getFileName().toString()))
                    .as("only the position and references are copied, never keep.wanted")
                    .containsExactlyInAnyOrder("abc.since", "refs");
        }
        assertThat(into.resolve("positions/refs/event"))
                .as("references are preserved alongside the position")
                .hasContent("reference");
    }

    /** Harm guarded: restoring a lock can split synchronization between running processes. */
    @Test
    void restoreRefusesAWantedLockAmongThePositions() throws Exception {
        final Path copy = copy("8008");
        Files.writeString(copy.resolve("positions").resolve(Keep.WANTED), "");

        assertThatThrownBy(() -> restore(copy, unit))
                .as("a copy cannot supply the live processes' backup gate")
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure ->
                                assertThat(failure.exitCode())
                                        .as("a lock in the copy is a configuration refusal")
                                        .isEqualTo(Exit.CONFIG));
        assertThat(state().resolve(Keep.WANTED))
                .as("the foreign lock is never restored")
                .doesNotExist();
        assertThat(unit.runs).as("the refused copy never reaches the homeserver").isZero();
        assertNothingMade();
    }

    /**
     * Harm guarded: restoring an earlier backup silently places a CA certificate and private key
     * into the account's configuration directory.
     */
    @Test
    @DisplayName("restore leaves any CA from an earlier backup out of the account")
    void restoreLeavesACaFromAnEarlierBackupBehind() throws Exception {
        final Path copy = copy("8008");
        Files.writeString(copy.resolve("ca.crt"), "the CA's certificate");
        Files.writeString(copy.resolve("ca.key"), "the CA's key");

        restore(copy, unit);

        assertThat(conf().resolveSibling("ca.crt"))
                .as("no CA certificate restored into the account")
                .doesNotExist();
        assertThat(conf().resolveSibling("ca.key"))
                .as("no CA private key restored into the account")
                .doesNotExist();
    }

    /** Harm guarded: an earlier version's published address comes back with its backup. */
    @Test
    @DisplayName("restore leaves an earlier backup's published address out of the settings")
    void restoreLeavesAPublishedAddressBehind() throws Exception {
        final Path copy = copy("8008");
        Files.writeString(
                copy.resolve("homeserver.conf"),
                "PORELO_MATRIX_PORT=8008\nPORELO_MATRIX_PUBLISH=192.0.2.1:8448\n"
                        + "PORELO_MATRIX_PUBLISH_NAME=host.example\n");

        restore(copy, unit);

        assertThat(conf()).as("only the port is restored").hasContent("PORELO_MATRIX_PORT=8008");
    }

    @Test
    @DisplayName("restore finds a database and leaves it as it is: nothing copied, nothing run")
    void restoreLeavesADatabaseAlone() throws Exception {
        final Path copy = copy("8008");
        unit.database = true;

        assertThat(restore(copy, unit).present()).as("present, no backup restored").isTrue();
        assertThat(unit.runs).as("runs of the homeserver's own").isZero();
        assertThat(backups()).as("no backups copied in").doesNotExist();
        assertThat(conf()).as("no settings written").doesNotExist();
    }

    @Test
    @DisplayName("restore refuses a copy made on another port, and makes nothing")
    void restoreRefusesAnotherPort() throws Exception {
        final Path copy = copy("8011");
        Files.createDirectories(conf().getParent());
        Files.writeString(conf(), "PORELO_MATRIX_PORT=8008\n", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
        assertThat(conf()).as("this account's settings").hasContent("PORELO_MATRIX_PORT=8008");
        assertThat(unit.runs).as("runs of the homeserver's own").isZero();
        assertNothingMade();
    }

    @Test
    @DisplayName("restore refuses a copy without a whole backup, and makes nothing")
    void restoreRefusesAnUnfinishedBackup() throws Exception {
        final Path copy = copy("8008");
        Files.delete(copy.resolve("database/meta/3"));

        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
        assertThat(conf()).as("no settings written").doesNotExist();
        assertNothingMade();
    }

    @Test
    @DisplayName(
            "restore refuses a copy holding a link, which could reach past it, and makes nothing")
    void restoreRefusesALink() throws Exception {
        final Path copy = copy("8008");
        Files.createSymbolicLink(
                copy.resolve("database/private/3/OPTIONS"), Path.of("/etc/passwd"));

        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
        assertThat(conf()).as("no settings written").doesNotExist();
        assertNothingMade();
    }

    @Test
    @DisplayName(
            "a restore whose run fails takes away all it made: settings, backups, positions,"
                    + " database")
    void aFailedRestoreLeavesNothing() throws Exception {
        final Path copy = copy("8008");
        unit.runExit = 1;

        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
        assertThat(unit.runs).as("runs of the homeserver's own").isEqualTo(1);
        assertThat(conf()).as("the settings it wrote").doesNotExist();
        assertNothingMade();
    }

    @Test
    @DisplayName(
            "restore refuses a copy whose positions hold anything but positions and references")
    void restoreRefusesAStrangePosition() throws Exception {
        final Path copy = copy("8008");
        Files.writeString(copy.resolve("positions/keep.lock"), "x");

        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
        assertThat(conf()).as("no settings written").doesNotExist();
        assertNothingMade();
    }

    @Test
    @DisplayName("restore refuses a homeserver that runs without its database")
    void restoreRefusesARunningHomeserver() throws Exception {
        final Path copy = copy("8008");
        unit.active = true;

        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
        assertNothingMade();
    }

    /** Harm guarded: a backup that says it is whole and holds no database to restore from. */
    @Test
    void aBackupHoldsTheHomeserversDatabaseAndItsSettings() throws Exception {
        Files.createDirectories(backups().resolve("meta"));
        Files.createDirectories(conf().getParent());
        Files.writeString(conf(), "PORELO_MATRIX_PORT=8008\n", StandardCharsets.UTF_8);
        final KeepTest.StandIn answering = new Snapshotting(5);
        answering.active = true;
        final Path into = Files.createDirectory(dir.resolve("into"));

        final KeepService.Backup answer = backup(into, answering, Duration.ofSeconds(1));

        assertThat(answer.id()).as("the backup it names").isEqualTo(7);
        assertThat(into.resolve("database/meta/7")).as("its mark").hasContent("snapshot");
        assertThat(into.resolve("database/private/7/CURRENT"))
                .as("the database")
                .hasContent("database");
        assertThat(into.resolve("homeserver.conf"))
                .as("the settings")
                .hasContent("PORELO_MATRIX_PORT=8008");
    }

    /** Harm guarded: another homeserver's data, whose name every account's id carries, is taken. */
    @Test
    void restoreRefusesAnotherServerName() throws Exception {
        final Path copy = copy("8008");
        Files.writeString(
                copy.resolve("homeserver.conf"),
                "PORELO_MATRIX_PORT=8008\n" + LocalHomeserver.SERVER_NAME + "=there.example\n");
        Files.createDirectories(conf().getParent());
        Files.writeString(
                conf(),
                "PORELO_MATRIX_PORT=8008\n" + LocalHomeserver.SERVER_NAME + "=here.example\n");

        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG))
                .hasMessageContaining("server name")
                .hasMessageContaining("there.example");
        assertThat(unit.runs).as("runs of the homeserver's own").isZero();
        assertNothingMade();
    }

    /**
     * Harm guarded: settings the copy only links to, read from wherever the link points and written
     * here as this account's; a link among the database would stop at its copying, this one not.
     */
    @Test
    void restoreRefusesSettingsThatAreALink() throws Exception {
        final Path copy = copy("8008");
        final Path elsewhere =
                Files.writeString(dir.resolve("elsewhere"), "PORELO_MATRIX_PORT=1\n");
        Files.delete(copy.resolve("homeserver.conf"));
        Files.createSymbolicLink(copy.resolve("homeserver.conf"), elsewhere);

        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG))
                .hasMessageContaining("neither a file nor a directory");
        assertThat(conf()).as("no settings written").doesNotExist();
        assertThat(unit.runs).as("runs of the homeserver's own").isZero();
    }

    /** Harm guarded: a failed restore leaves something behind, and nobody hears what. */
    @Test
    void whatAFailedRestoreCouldNotTakeAwayIsNamed() throws Exception {
        final Path copy = copy("8008");
        final Path stuck = backups().resolve("meta");
        final KeepTest.StandIn failing =
                new KeepTest.StandIn() {
                    @Override
                    public int runOnce(final List<String> args, final Map<String, String> secrets) {
                        stuck.toFile().setWritable(false);
                        return 1;
                    }
                };
        try {
            assertThatThrownBy(() -> restore(copy, failing))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG))
                    .hasMessageContaining("left")
                    .hasMessageContaining(backups().toString());
        } finally {
            stuck.toFile().setWritable(true);
        }
    }

    /**
     * Harm guarded: a dead backup's snapshot, older than the positions, is taken for this one, so
     * the restored relay never hands over what came between them.
     */
    @Test
    void aSnapshotADeadBackupAskedForIsNotTakenForThisOne() throws Exception {
        final Path state = Files.createDirectories(state());
        final Path position = state.resolve("abc.since");
        Files.writeString(position, "before the dead backup's snapshot finished\n");
        final Path into = Files.createDirectory(dir.resolve("into"));
        final Path meta = Files.createDirectories(backups().resolve("meta"));
        // Each snapshot takes a moment; the dead backup's, number 6, finishes after the first
        // signal.
        final String moved = "moved on since the dead backup's snapshot began\n";
        final KeepTest.StandIn late;
        try (var timer = Executors.newSingleThreadScheduledExecutor()) {
            late =
                    new KeepTest.StandIn() {
                        private long last = 5;

                        @Override
                        public void signalBackup() {
                            signals++;
                            final long snapshot = ++last;
                            timer.schedule(
                                    () -> {
                                        Files.writeString(position, moved);
                                        return Files.writeString(
                                                meta.resolve(Long.toString(snapshot)), "snapshot");
                                    },
                                    100,
                                    TimeUnit.MILLISECONDS);
                        }
                    };
            late.active = true;

            final KeepService.Backup answer = backup(into, late, Duration.ofSeconds(5));

            assertThat(answer.id())
                    .as("a snapshot asked for under this backup's locks, not number 6")
                    .isEqualTo(7);
        }
        assertThat(late.signals).as("one to drain, one of its own").isEqualTo(2);
        assertThat(into.resolve("positions/abc.since"))
                .as("the positions, copied once the earlier snapshot is done")
                .hasContent(moved.strip());
    }

    /**
     * Harm guarded: a snapshot that finished during the copy has its mark there and not all its
     * files, and a restore takes the newest mark.
     */
    @Test
    void aMarkNewerThanTheOneReportedDoesNotStayInTheCopy() throws Exception {
        final Path meta = Files.createDirectories(dir.resolve("backups/meta"));
        Files.writeString(meta.resolve("7"), "reported");
        Files.writeString(meta.resolve("8"), "finished during the copy");
        Files.writeString(meta.resolve("6"), "older");
        final Path copy = dir.resolve("copy");
        Files.createDirectories(copy);

        KeepService.copySnapshot(dir.resolve("backups"), copy, 7);

        assertThat(copy.resolve("meta/8")).as("a restore cannot take it").doesNotExist();
        assertThat(copy.resolve("meta/7")).as("what was reported").exists();
        assertThat(copy.resolve("meta/6")).as("an older one is whole").exists();
    }

    /** Harm guarded: a second backup empties the copy the first one reported as made. */
    @Test
    void aSecondBackupIntoTheSameDirectoryLeavesTheFirstOnesCopyWhole() throws Exception {
        final Path into = Files.createDirectory(dir.resolve("into"));
        Files.createDirectories(backups().resolve("meta"));
        final CountDownLatch checkedEmpty = new CountDownLatch(1);
        final CountDownLatch firstDone = new CountDownLatch(1);
        final Snapshotting second =
                new Snapshotting(100) {
                    @Override
                    public boolean active() {
                        checkedEmpty.countDown();
                        try {
                            firstDone.await();
                        } catch (final InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return true;
                    }
                };
        final CompletableFuture<Failure> refused =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                backup(into, second, Duration.ofSeconds(5));
                                return null;
                            } catch (final Failure failure) {
                                return failure;
                            }
                        });
        checkedEmpty.await();

        backup(into, new Snapshotting(5), Duration.ofSeconds(5));
        firstDone.countDown();

        assertThat(refused.get(30, TimeUnit.SECONDS))
                .as("the second is refused, as a directory no longer empty")
                .isNotNull()
                .hasMessageContaining("not empty");
        assertThat(into.resolve("database/meta/7")).as("the first one's copy stays").exists();
    }

    /** Harm guarded: a stale backup loses newer conversation data. */
    @Test
    void anUnchangedBackupIdDoesNotCountAsANewBackup() throws Exception {
        final Path meta = Files.createDirectories(backups().resolve("meta"));
        Files.writeString(meta.resolve("7"), "old snapshot");
        final Path into = Files.createDirectory(dir.resolve("into"));
        unit.active = true;
        assertThatThrownBy(() -> backup(into, unit, Duration.ZERO))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode())
                                    .as("a new snapshot can be retried")
                                    .isEqualTo(Exit.TEMPORARY);
                            assertThat(failure.getMessage())
                                    .as("the unit did not publish a newer snapshot")
                                    .contains("made no backup");
                        });
        assertThat(into).as("no stale copy can be mistaken for a fresh one").isEmptyDirectory();
    }

    /** Harm guarded: backup cancellation is ignored. */
    @Test
    void anInterruptedBackupWaitStopsAndRemovesItsPartialCopy() throws Exception {
        Files.createDirectories(backups());
        final Path into = Files.createDirectory(dir.resolve("into"));
        unit.active = true;
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> backup(into, unit, Duration.ofMillis(300)))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> {
                                assertThat(failure.exitCode())
                                        .as("interruption is retryable")
                                        .isEqualTo(Exit.TEMPORARY);
                                assertThat(failure.getMessage())
                                        .as("cancellation stops the wait before its deadline")
                                        .contains("interrupted while waiting");
                            });
            assertThat(Thread.currentThread().isInterrupted())
                    .as("caller retains cancellation")
                    .isTrue();
            assertThat(into).as("no partial copy remains").isEmptyDirectory();
        } finally {
            Thread.interrupted();
        }
    }

    /** Harm guarded: unrelated metadata crashes restoration. */
    @Test
    void restoreIgnoresNonNumericMetadataAndReportsTheRestoredId() throws Exception {
        final Path copy = copy("8008");
        Files.writeString(copy.resolve("database/meta/not-a-backup"), "unrelated");
        final KeepService.Restored result = restore(copy, unit);
        assertThat(result.id()).as("only numeric metadata identifies a backup").isEqualTo(3);
        assertThat(state().resolve(Keep.MARKER))
                .as("next setup must retake the restored account")
                .hasContent("3");
    }

    /** Harm guarded: cancellation is ignored while a poll blocks a backup. */
    @Test
    void anInterruptedLockWaitStopsBeforeSignallingABackup() throws Exception {
        final Path state = Files.createDirectories(state());
        Files.createDirectories(backups());
        final Path into = Files.createDirectory(dir.resolve("into"));
        unit.active = true;
        try (var channel = Keep.lockFile(state);
                var held = channel.lock()) {
            Thread.currentThread().interrupt();
            try {
                assertThatThrownBy(() -> backup(into, unit, Duration.ZERO, Duration.ofMillis(300)))
                        .isInstanceOfSatisfying(
                                Failure.class,
                                failure -> {
                                    assertThat(failure.exitCode())
                                            .as("lock wait can be retried")
                                            .isEqualTo(Exit.TEMPORARY);
                                    assertThat(failure.getMessage())
                                            .as("cancellation rather than deadline exhaustion")
                                            .contains("interrupted while waiting");
                                });
                assertThat(unit.signals).as("no backup starts after cancellation").isZero();
            } finally {
                Thread.interrupted();
            }
        }
    }

    /** Harm guarded: invalid restored references lose message identities. */
    @Test
    void restoreRefusesAFileNamedRefs() throws Exception {
        final Path copy = copy("8008");
        Files.writeString(copy.resolve("positions/refs"), "not a directory");
        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode())
                                    .as("invalid backup is configuration")
                                    .isEqualTo(Exit.CONFIG);
                            assertThat(failure.getMessage())
                                    .as("references must be a directory")
                                    .contains("neither a poll position nor the references");
                        });
        assertNothingMade();
        assertThat(unit.runs).as("invalid references never reach the restore process").isZero();
    }
}
