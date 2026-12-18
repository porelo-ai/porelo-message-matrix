package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code backup <dir>} and {@code restore <dir>}: the local homeserver's conversation copied into a
 * directory and put back on another machine, for the host's playbook, not for Porelo. The command
 * checks the directory and finds the account's places in its environment; what is copied is {@link
 * KeepService}'s. Here too: taking the administrator back after a restore, and the lock every poll
 * shares with a backup.
 */
final class Keep {

    static final List<String> VERBS = List.of("backup", "restore");

    /** In the state directory: held shared by every poll, and alone by a backup. */
    static final String LOCK = "keep.lock";

    /** In the state directory: a backup holds off new polls while existing polls finish. */
    static final String WANTED = "keep.wanted";

    /**
     * In the state directory: left by a restore, so the next setup takes the administrator back.
     */
    static final String MARKER = "restored";

    /** For a backup of a busy room, measured at about one second: a wide margin. */
    static final Duration BACKUP_WAIT = Duration.ofSeconds(60);

    /** A backup waits for the polls to end their long sync, and for another backup. */
    private static final Duration LOCK_WAIT = Duration.ofSeconds(180);

    private Keep() {}

    /** How long a backup waits for the polls' and another backup's locks. */
    static Duration lockWait() {
        return PollService.outlastingASync(Limits.services(LOCK_WAIT));
    }

    static void run(
            final String verb,
            final List<String> args,
            final Map<String, String> env,
            final Unit unit,
            final PrintStream out,
            final PrintStream err)
            throws Failure {
        if (args.size() != 1
                || args.getFirst().isBlank()
                || !Path.of(args.getFirst()).isAbsolute()) {
            throw new Failure(Exit.USAGE, "usage: " + verb + " <absolute directory>");
        }
        final Path dir = Path.of(args.getFirst());
        final ObjectNode answer =
                "backup".equals(verb)
                        ? backup(dir, env, unit, Limits.machines(BACKUP_WAIT), lockWait(), err)
                        : restore(dir, env, unit, err);
        try {
            out.println(MatrixClient.JSON.writeValueAsString(answer));
        } catch (final JacksonException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
    }

    /** Where the unit has the homeserver write its backups: {@code %S/porelo/matrix/backups}. */
    static Path backups(final Map<String, String> env) throws Failure {
        final String xdg = env.get("XDG_STATE_HOME");
        if (xdg != null && Path.of(xdg).isAbsolute()) {
            return Path.of(xdg, "porelo", "matrix", "backups");
        }
        final String home = env.get("HOME");
        if (home == null || !Path.of(home).isAbsolute()) {
            throw new Failure(
                    Exit.CONFIG,
                    "neither XDG_STATE_HOME nor HOME names an absolute directory for the backups");
        }
        return Path.of(home, ".local", "state", "porelo", "matrix", "backups");
    }

    /** A backup by the account {@code env} names, waiting for the locks as long as a poll holds. */
    static ObjectNode backup(
            final Path dir,
            final Map<String, String> env,
            final Unit unit,
            final Duration wait,
            final PrintStream err)
            throws Failure {
        return backup(dir, env, unit, wait, lockWait(), err);
    }

    /** A backup with one bounded budget for acquiring its locks, as the helper reads its answer. */
    static ObjectNode backup(
            final Path dir,
            final Map<String, String> env,
            final Unit unit,
            final Duration wait,
            final Duration lockWait,
            final PrintStream err)
            throws Failure {
        final KeepService.Backup backup =
                service(env, unit, err).backup(new KeepService.BackupRequest(dir, wait, lockWait));
        return MatrixClient.JSON.createObjectNode().put("backup", backup.id());
    }

    /** A restore by the account {@code env} names, as the helper reads its answer. */
    static ObjectNode restore(
            final Path dir, final Map<String, String> env, final Unit unit, final PrintStream err)
            throws Failure {
        final KeepService.Restored restored =
                service(env, unit, err).restore(new KeepService.RestoreRequest(dir));
        return restored.present()
                ? MatrixClient.JSON.createObjectNode().put("restore", "present")
                : MatrixClient.JSON.createObjectNode().put("restore", restored.id());
    }

    /** The service for the account {@code env} names, its progress on {@code err}. */
    private static KeepService service(
            final Map<String, String> env, final Unit unit, final PrintStream err) {
        return new KeepService(
                unit,
                new KeepService.Places() {
                    @Override
                    public Path home() throws Failure {
                        return HomeserverConf.directory(env);
                    }

                    @Override
                    public Path backups() throws Failure {
                        return Keep.backups(env);
                    }

                    @Override
                    public Path state() throws Failure {
                        return StateDirectory.of(env);
                    }
                },
                () -> new Progress(err));
    }

    // --- after a restore
    // ------------------------------------------------------------------------------------------

    /** Whether a restore left its marker, which only the next setup removes. */
    static boolean restored(final Map<String, String> env) throws Failure {
        return Files.isRegularFile(StateDirectory.of(env).resolve(MARKER));
    }

    /**
     * How the administrator is taken back, should the homeserver be the account's own and just
     * restored from a copy: never where {@code local} is none.
     */
    static Administrator.Retake retaking(
            final MatrixClient nobody,
            final Map<String, String> env,
            final @Nullable Unit local,
            final PrintStream err) {
        return () ->
                local != null && restored(env)
                        ? retake(nobody, nobody.config().homeserver(), env, local, err)
                        : null;
    }

    /**
     * The administrator of a restored homeserver taken back, since Porelo's vault came not with the
     * copy: its password set anew in a run of the homeserver's own while the unit is stopped, its
     * other sessions logged out, and the marker removed.
     */
    static Accounts.Session retake(
            final MatrixClient nobody,
            final URI url,
            final Map<String, String> env,
            final Unit unit,
            final PrintStream err)
            throws Failure {
        return retake(nobody, url, env, unit, Limits.machines(ReadinessProbe.START_TIMEOUT), err);
    }

    /** Retakes with a bounded restart wait, including when the unit never answers. */
    static Accounts.Session retake(
            final MatrixClient nobody,
            final URI url,
            final Map<String, String> env,
            final Unit unit,
            final Duration within,
            final PrintStream err)
            throws Failure {
        final String password =
                resetAdministrator(url, env, unit, within, "restored homeserver", err);
        final Accounts.Session session = Accounts.alone(nobody, Administrator.ADMIN, password);
        try {
            Files.deleteIfExists(StateDirectory.of(env).resolve(MARKER));
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG, "cannot remove the restore's marker: " + ex.getMessage(), ex);
        }
        return session;
    }

    /**
     * A new password for the administrator, set in a run of the account's own homeserver while its
     * unit is stopped, and answered once the homeserver is up again on {@code url}. No session is
     * ended here. {@code what} names the homeserver in the progress and the failure.
     */
    static String resetAdministrator(
            final URI url,
            final Map<String, String> env,
            final Unit unit,
            final Duration within,
            final String what,
            final PrintStream err)
            throws Failure {
        final String password = Accounts.password();
        final Ran ran;
        try (Progress progress = new Progress(err)) {
            progress.phase("stopping the " + what);
            unit.stop();
            try {
                progress.phase("waiting for the homeserver administrator reset run");
                ran =
                        unit.runOnce(
                                List.of(),
                                Map.of(
                                        "TUWUNEL_ADMIN_EXECUTE",
                                        "[\"users reset-password "
                                                + Administrator.ADMIN
                                                + " "
                                                + password
                                                + "\", \"server shutdown\"]"),
                                List.of(password));
            } finally {
                progress.phase("starting the " + what);
                unit.start();
            }
        }
        ReadinessProbe.awaitUp(url, within, env, unit, err, password);
        if (!ran.ok()) {
            throw new Failure(
                    Exit.CONFIG,
                    "the "
                            + what
                            + "'s administrator '"
                            + Administrator.ADMIN
                            + "' could not be taken back: its run "
                            + ran.failure());
        }
        return password;
    }

    // --- the lock poll and backup share
    // ------------------------------------------------------------------------------------------

    static FileChannel lockFile(final Path state) throws IOException {
        return lockFile(state, LOCK);
    }

    /** The lock file {@code name} in the state directory, made if missing. */
    static FileChannel lockFile(final Path state, final String name) throws IOException {
        return FileChannel.open(
                state.resolve(name),
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE);
    }

    /**
     * For a poll: 75 while a backup holds it, never a wait, so a backup that hangs never hangs the
     * polls with it; Porelo polls again.
     */
    static FileLock shared(final FileChannel channel, final Path state)
            throws IOException, Failure {
        try (FileChannel wanted = lockFile(state, WANTED);
                FileLock intent = shared(wanted)) {
            return shared(channel);
        }
    }

    private static FileLock shared(final FileChannel channel) throws IOException, Failure {
        @Nullable FileLock lock;
        try {
            lock = channel.tryLock(0, Long.MAX_VALUE, true);
        } catch (final OverlappingFileLockException ex) {
            lock = null;
        }
        if (lock == null) {
            throw new Failure(
                    Exit.TEMPORARY,
                    "a backup is copying the poll positions; poll again once it has ended");
        }
        return lock;
    }
}
