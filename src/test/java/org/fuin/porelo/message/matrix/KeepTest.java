package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The commands {@code backup} and {@code restore}: their usage, the places they find in the
 * environment and what they print; taking the administrator back after a restore; and the lock poll
 * and backup share. What a backup and a restore do is {@code KeepServiceTest}'s.
 */
class KeepTest {

    @TempDir private Path dir;

    private Map<String, String> env;

    @BeforeEach
    void setUp() {
        env =
                Map.of(
                        "HOME", dir.resolve("home").toString(),
                        "XDG_CONFIG_HOME", dir.resolve("config").toString(),
                        "XDG_STATE_HOME", dir.resolve("state").toString());
    }

    /** Harm guarded: a relative directory is copied into wherever the helper happens to run. */
    @ParameterizedTest
    @ValueSource(strings = {"backup", "restore"})
    void anythingButOneAbsoluteDirectoryIsAUsageError(final String verb) {
        for (final List<String> args :
                List.of(
                        List.<String>of(),
                        List.of("relative"),
                        List.of(" "),
                        List.of("/a", "/b"))) {
            assertThatThrownBy(
                            () ->
                                    Keep.run(
                                            verb,
                                            args,
                                            env,
                                            new StandIn(),
                                            new PrintStream(PrintStream.nullOutputStream()),
                                            new PrintStream(PrintStream.nullOutputStream())))
                    .as("%s", args)
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> assertThat(failure.exitCode()).isEqualTo(Exit.USAGE))
                    .hasMessage("usage: " + verb + " <absolute directory>");
        }
        assertThat(dir).as("nothing made").isEmptyDirectory();
    }

    /** Harm guarded: a backup must reveal its active phase without breaking its JSON answer. */
    @Test
    void aBackupNamesItsPhasesBeforeDoingTheirWork() throws Exception {
        Files.createDirectories(Keep.backups(env).resolve("meta"));
        Files.createDirectories(conf().getParent());
        Files.writeString(conf(), "PORELO_MATRIX_PORT=8008\n");
        final Path into = Files.createDirectory(dir.resolve("into"));
        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        final StandIn answering =
                new StandIn() {
                    private long last;

                    @Override
                    public void signalBackup() throws Failure {
                        assertThat(stderr.toString(StandardCharsets.UTF_8))
                                .as("the snapshot phase is visible before the signal is sent")
                                .contains("waiting for the homeserver snapshot");
                        signals++;
                        last++;
                        try {
                            final Path backups = Keep.backups(env);
                            Files.createDirectories(backups.resolve("private/" + last));
                            Files.writeString(
                                    backups.resolve("private/" + last + "/CURRENT"), "database");
                            Files.writeString(backups.resolve("meta/" + last), "snapshot");
                        } catch (final IOException failure) {
                            throw new Failure(
                                    Exit.CONFIG, "cannot make the test snapshot", failure);
                        }
                    }
                };
        answering.active = true;
        Keep.run(
                "backup",
                List.of(into.toString()),
                env,
                answering,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));

        assertThat(
                        stderr.toString(StandardCharsets.UTF_8)
                                .lines()
                                .map(line -> line.replaceFirst(" \\(.*\\)$", ""))
                                .toList())
                .as("each wait and copy is named when its phase starts")
                .containsExactly(
                        "waiting for the backup locks",
                        "waiting for the homeserver snapshot",
                        "copying the poll positions",
                        "waiting for the homeserver snapshot",
                        "copying the homeserver backup");
        assertThat(stdout.toString(StandardCharsets.UTF_8))
                .as("stdout remains exactly the existing single JSON answer")
                .isEqualTo("{\"backup\":2}" + System.lineSeparator());
        assertThat(into.resolve("positions")).as("the state directory found").isDirectory();
        assertThat(into.resolve("homeserver.conf"))
                .as("the settings found in the configuration directory")
                .hasContent("PORELO_MATRIX_PORT=8008");
    }

    /** A homeserver that only says what it is asked, and counts what it is told to do. */
    static class StandIn implements Unit {

        boolean active;

        boolean database;

        int runExit;

        int runs;

        int signals;

        @Override
        public boolean installed() {
            return true;
        }

        @Override
        public boolean active() {
            return active;
        }

        @Override
        public String state() {
            return active ? "active" : "inactive";
        }

        @Override
        public List<String> recentLog() {
            return List.of();
        }

        @Override
        public void start() {
            active = true;
        }

        @Override
        public void stop() {
            active = false;
        }

        @Override
        public boolean hasDatabase() {
            return database;
        }

        @Override
        public void removeDatabase() {
            database = false;
        }

        @Override
        public void signalBackup() throws Failure {
            signals++;
        }

        @Override
        public Ran runOnce(
                final List<String> args,
                final Map<String, String> secrets,
                final List<String> withheld) {
            runs++;
            // As podman does with a volume it is given: made by the run.
            database = true;
            return new Ran(runExit, "");
        }
    }

    /** Harm guarded: the reset run repeats the password it was given, and its words are shown. */
    @Test
    void theResetRunIsToldToWithholdItsPassword() throws Exception {
        final List<String> told = new java.util.ArrayList<>();
        final String[] given = {""};
        final Unit retaking =
                new StandIn() {
                    @Override
                    public Ran runOnce(
                            final List<String> args,
                            final Map<String, String> secrets,
                            final List<String> withheld) {
                        final String execute = secrets.get("TUWUNEL_ADMIN_EXECUTE");
                        given[0] =
                                execute.substring(
                                        execute.indexOf("porelo ") + 7, execute.indexOf("\", "));
                        told.addAll(withheld);
                        return new Ran(1, "");
                    }
                };
        Files.createDirectories(HomeserverToken.directory(env));
        Files.writeString(HomeserverToken.file(env), "Q7\n");
        try {
            Keep.retake(
                    new MatrixClient(new Config(URI.create("http://127.0.0.1:1"), "", null, true)),
                    URI.create("http://127.0.0.1:1"),
                    env,
                    retaking,
                    Duration.ZERO,
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        } catch (final Failure failure) {
            // The stand-in's homeserver never answers; only what the run was told matters here.
        }
        assertThat(told).as("what the reset run withholds").contains(given[0]);
    }

    /** Harm guarded: the actual retake call must protect the password generated for its run. */
    @Test
    void retakingNeverDisclosesItsGeneratedPasswordOnAStartTimeout() throws Exception {
        final String[] captured = {""};
        final Unit retaking =
                new StandIn() {
                    @Override
                    public Ran runOnce(
                            final List<String> args,
                            final Map<String, String> secrets,
                            final List<String> withheld) {
                        final String execute = secrets.get("TUWUNEL_ADMIN_EXECUTE");
                        captured[0] =
                                execute.substring(
                                        execute.indexOf("porelo ") + 7, execute.indexOf("\", "));
                        return new Ran(0, "");
                    }

                    @Override
                    public List<String> recentLog() {
                        // Spacing avoids the generic token-shape guard so this exercises the
                        // wiring.
                        return List.of("Error: " + String.join(" ", captured[0].split("")));
                    }
                };
        Files.createDirectories(HomeserverToken.directory(env));
        Files.writeString(HomeserverToken.file(env), "Q7\n");
        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        try {
            Keep.retake(
                    new MatrixClient(new Config(URI.create("http://127.0.0.1:1"), "", null, true)),
                    URI.create("http://127.0.0.1:1"),
                    env,
                    retaking,
                    Duration.ZERO,
                    new PrintStream(stderr, true, StandardCharsets.UTF_8));
            throw new AssertionError("the restarted homeserver must time out");
        } catch (final Failure failure) {
            Main.reportFailure(
                    "setup", failure, new PrintStream(stderr, true, StandardCharsets.UTF_8));
        }
        assertThat(captured[0].length()).as("the run supplied a generated password").isEqualTo(32);
        final String printed = stderr.toString(StandardCharsets.UTF_8);
        assertThat(printed.lines().toList())
                .as("retake progress and the final failure all reach the command's stream")
                .hasSize(6)
                .startsWith(
                        "stopping the restored homeserver (0 s)",
                        "waiting for the homeserver administrator reset run (0 s)",
                        "starting the restored homeserver (0 s)",
                        "waiting for the homeserver on 127.0.0.1:1 (0 s of 0)");
        assertThat(
                        printed.lines()
                                .limit(4)
                                .collect(java.util.stream.Collectors.joining())
                                .replace(" ", ""))
                .as("the actual retake progress stream never includes its generated password")
                .doesNotContain(captured[0]);
        assertThat(printed.replace(" ", "").contains(captured[0]))
                .as("the generated password cannot reach stderr even with spacing")
                .isFalse();
        assertThat(
                        printed.lines()
                                .toList()
                                .getLast()
                                .equals(
                                        "the homeserver's last error was withheld: it held a"
                                                + " secret"))
                .as("retake supplies its generated password to the diagnostic filter")
                .isTrue();
    }

    /** Harm guarded: a blocking restore must announce its run before entering it. */
    @Test
    void aRestoreNamesItsRunBeforeStartingIt() throws Exception {
        final Path saved = copy("8008");
        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        final StandIn restoring =
                new StandIn() {
                    @Override
                    public Ran runOnce(
                            final List<String> args,
                            final Map<String, String> secrets,
                            final List<String> withheld) {
                        assertThat(stderr.toString(StandardCharsets.UTF_8).lines().toList())
                                .as("the phase is visible before the blocking restore begins")
                                .containsExactly("waiting for the homeserver restore run (0 s)");
                        return super.runOnce(args, secrets, withheld);
                    }
                };
        Keep.run(
                "restore",
                List.of(saved.toString()),
                env,
                restoring,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        assertThat(stdout.toString(StandardCharsets.UTF_8))
                .as("restore retains its existing single JSON answer")
                .isEqualTo("{\"restore\":3}" + System.lineSeparator());
        assertThat(conf()).as("the settings written where the environment names").exists();
        assertThat(Keep.restored(env)).as("the marker in the state directory").isTrue();
        assertThat(Keep.backups(env).resolve("meta/3")).as("the backups put back").exists();
    }

    /** Harm guarded: the helper takes a restore that found a database for one that put it back. */
    @Test
    void aRestoreThatFoundADatabaseSaysSo() throws Exception {
        final Path saved = copy("8008");
        final StandIn present = new StandIn();
        present.database = true;
        final ByteArrayOutputStream stdout = new ByteArrayOutputStream();

        Keep.run(
                "restore",
                List.of(saved.toString()),
                env,
                present,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(PrintStream.nullOutputStream()));

        assertThat(stdout.toString(StandardCharsets.UTF_8))
                .isEqualTo("{\"restore\":\"present\"}" + System.lineSeparator());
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

    private Path conf() throws Failure {
        return HomeserverConf.directory(env).resolve("homeserver.conf");
    }

    /** A stand-in saying what was done to the homeserver, in order. */
    private static class Recording extends StandIn {

        final List<String> done = new java.util.ArrayList<>();

        @Override
        public void stop() {
            done.add("stop");
            super.stop();
        }

        @Override
        public void start() {
            done.add("start");
            super.start();
        }
    }

    /** Harm guarded: a password taken back from a run that failed leaves the homeserver down. */
    @Test
    void takingTheAdministratorBackStartsTheHomeserverAgainWhateverItsRunDoes() throws Exception {
        final Recording failing =
                new Recording() {
                    @Override
                    public Ran runOnce(
                            final List<String> args,
                            final Map<String, String> secrets,
                            final List<String> withheld) {
                        done.add("run");
                        throw new IllegalStateException("the run fell over");
                    }
                };
        final MatrixClient nobody =
                new MatrixClient(
                        Config.from(
                                Map.of(
                                        Config.HOMESERVER,
                                        "http://127.0.0.1:9",
                                        Config.ACCESS_TOKEN,
                                        "t")));

        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        assertThatThrownBy(
                        () ->
                                Keep.retake(
                                        nobody,
                                        URI.create("http://127.0.0.1:9"),
                                        env,
                                        failing,
                                        Duration.ofMillis(1),
                                        new PrintStream(stderr, true, StandardCharsets.UTF_8)))
                .as("the failed one-off run still reports its failure after restarting")
                .hasMessageContaining("the run fell over");

        assertThat(stderr.toString(StandardCharsets.UTF_8).lines().toList())
                .as("retake announces stopping, its one-off run, and starting after a failure")
                .containsExactly(
                        "stopping the restored homeserver (0 s)",
                        "waiting for the homeserver administrator reset run (0 s)",
                        "starting the restored homeserver (0 s)");
        assertThat(failing.done)
                .as("stopped, run, started")
                .containsExactly("stop", "run", "start");
        assertThat(failing.active).as("running again").isTrue();
    }

    /** Harm guarded: an unreleasable poll lock blocks backups. */
    @Test
    void closingTheReturnedSharedLockAllowsAnExclusiveWriter() throws Exception {
        final Path state = Files.createDirectories(StateDirectory.of(env));
        try (var channel = Keep.lockFile(state)) {
            try (var held = Keep.shared(channel, state)) {
                assertThat(held).as("the caller owns a releasable lock").isNotNull();
                assertThat(held.isValid()).as("the returned lock is held").isTrue();
            }
            try (var writer = channel.tryLock()) {
                assertThat(writer)
                        .as("closing the poll lock releases the position file")
                        .isNotNull();
            }
        }
    }
}
