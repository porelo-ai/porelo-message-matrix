package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A verb reaches the account's own homeserver only through the user session it was given. Harm
 * guarded: a test that runs a lifecycle verb stopping the machine's own homeserver and removing its
 * database, through the session the test process inherited.
 *
 * <p>{@code systemctl} and {@code podman} are stand-ins on the given {@code PATH} that only note
 * how they were called; no verb ever runs against a real session here.
 */
class UserSessionTest {

    private Path dir;

    private Path calls;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @BeforeEach
    void standIns() throws IOException {
        // Under target, since a temporary folder in memory may not let a script run.
        Files.createDirectories(Path.of("target"));
        dir = Files.createTempDirectory(Path.of("target").toAbsolutePath(), "session-");
        calls = dir.resolve("calls");
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        standIn(bin.resolve("systemctl"), "systemctl", "*LoadState*) echo loaded ;;");
        standIn(bin.resolve("podman"), "podman", "");
        Files.writeString(bin.resolve("show-env"), "#!/bin/sh\nexport -p >> '" + calls + "'\n");
        Files.setPosixFilePermissions(
                bin.resolve("show-env"), PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    @DisplayName("A bare clear without the account's session ends 78 and launches nothing")
    void aClearWithoutASessionLaunchesNothing() throws Exception {
        final Map<String, String> env = environment();
        final Path backup = Files.createDirectories(Keep.backups(env)).resolve("kept");
        Files.writeString(backup, "a backup");

        final int exit = clear(env);

        assertThat(exit).as("refused as configuration, said: %s", said()).isEqualTo(Exit.CONFIG);
        assertThat(said()).as("why").contains("XDG_RUNTIME_DIR");
        assertThat(launched()).as("commands launched").isEmpty();
        assertThat(backup).as("nothing deleted before the refusal").exists();
    }

    @Test
    @DisplayName("A relative XDG_RUNTIME_DIR names no session and is refused as none")
    void aRelativeRuntimeDirectoryIsRefused() {
        final Map<String, String> env = environment();
        env.put("XDG_RUNTIME_DIR", "run/user");

        final int exit = clear(env);

        assertThat(exit).as("refused as configuration, said: %s", said()).isEqualTo(Exit.CONFIG);
    }

    @Test
    @DisplayName("A bare clear launches its commands from the given PATH, in the given session")
    void aClearLaunchesInTheGivenSession() throws IOException {
        final Map<String, String> env = environment();
        final Path runtime = Files.createDirectories(dir.resolve("runtime"));
        env.put("XDG_RUNTIME_DIR", runtime.toString());

        final int exit = clear(env);

        assertThat(exit).as("cleared, said: %s", said()).isEqualTo(Exit.OK);
        final String in = " runtime=" + runtime;
        assertThat(launched())
                .as("each command, each in the given session")
                .containsExactly(
                        "systemctl --user show "
                                + LocalHomeserver.UNIT
                                + " -p LoadState --value"
                                + in,
                        "systemctl --user is-enabled -q " + LocalHomeserver.UNIT + in,
                        "systemctl --user is-active -q " + LocalHomeserver.UNIT + in,
                        "systemctl --user disable --now " + LocalHomeserver.UNIT + in,
                        "podman volume exists " + LocalHomeserver.VOLUME + in,
                        "podman volume rm -f " + LocalHomeserver.VOLUME + in);
    }

    @Test
    @DisplayName("A launch is given the session's variables, never a secret or what this JVM has")
    void aLaunchCarriesNoSecret() throws Exception {
        final Map<String, String> env = environment();
        env.put("XDG_RUNTIME_DIR", dir.toString());
        env.put(Config.ADMIN_TOKEN, "admin-marker-3e1f");

        final Process shown = UserSession.of(env).command(List.of("show-env")).start();

        assertThat(shown.waitFor()).as("the stand-in ran").isZero();
        assertThat(launched())
                .as("the launch's whole environment")
                .anyMatch(
                        line -> line.contains("XDG_RUNTIME_DIR=") && line.contains(dir.toString()))
                .noneMatch(line -> line.contains(System.getenv("PATH")))
                .noneMatch(line -> line.contains("admin-marker-3e1f"));
    }

    @Test
    @DisplayName("Empty and relative PATH entries are passed over")
    void emptyAndRelativePathEntriesArePassedOver() throws Exception {
        final Map<String, String> env = environment();
        env.put("XDG_RUNTIME_DIR", dir.toString());
        env.put("PATH", "::relative:" + dir.resolve("bin"));

        final ProcessBuilder found = UserSession.of(env).command(List.of("podman", "info"));

        assertThat(found.command().getFirst())
                .as("the stand-in, found past the empty and relative entries")
                .isEqualTo(dir.resolve("bin").resolve("podman").toString());
    }

    @Test
    @DisplayName("A clear that podman refuses reports podman's exit code and its own words")
    void aClearReportsWhatPodmanSaid() throws Exception {
        standIn(
                dir.resolve("bin").resolve("podman"),
                "podman",
                "\"volume rm\"*) echo 'Error: volume porelo-homeserver is being used by the"
                        + " following container: 1a2b' >&2; exit 2 ;;");

        clear(session());

        assertThat(said())
                .as("the clear's report")
                .contains("exited 2")
                .contains("is being used by the following container: 1a2b");
    }

    @Test
    @DisplayName("A clear that systemctl refuses reports systemctl's exit code and its own words")
    void aClearReportsWhatSystemctlSaid() throws Exception {
        standIn(
                dir.resolve("bin").resolve("systemctl"),
                "systemctl",
                "*LoadState*) echo loaded ;; \"--user disable\"*) echo 'Failed to disable"
                        + " unit: Access denied' >&2; exit 1 ;;");

        clear(session());

        assertThat(said())
                .as("the clear's report")
                .contains("exited 1")
                .contains("Failed to disable unit: Access denied");
    }

    @Test
    @DisplayName("A registration token podman repeats is withheld from the report")
    void aTokenRepeatedByPodmanIsWithheld() throws Exception {
        final Map<String, String> env = session();
        final Path token = HomeserverToken.file(env);
        Files.createDirectories(token.getParent());
        Files.writeString(token, "token-marker-9c2d\n");
        standIn(
                dir.resolve("bin").resolve("podman"),
                "podman",
                "\"volume rm\"*) read -r t < '"
                        + token
                        + "'; echo \"cannot remove, token $t\" >&2; exit 2 ;;");

        clear(env);

        assertThat(said())
                .as("the clear's report")
                .contains("exited 2", "cannot remove, token <withheld>")
                .doesNotContain("token-marker-9c2d");
    }

    @Test
    @DisplayName("Output past the bound is cut from its start, and the cut is said")
    void longOutputIsCutAndTheCutSaid() throws Exception {
        standIn(
                dir.resolve("bin").resolve("podman"),
                "podman",
                "\"volume rm\"*) i=0; while [ $i -lt 40 ]; do echo \"line $i\" >&2;"
                        + " i=$((i+1)); done; exit 2 ;;");

        clear(session());

        assertThat(said())
                .as("the clear's report")
                .contains("(earlier output cut)", "line 39")
                .doesNotContain("line 0 ");
    }

    @Test
    @DisplayName("A database podman will not remove fails with podman's exit code and words")
    void aRemovalPodmanRefusesSaysWhy() throws Exception {
        standIn(
                dir.resolve("bin").resolve("podman"),
                "podman",
                "\"volume rm\"*) echo 'Error: volume porelo-homeserver is being used by the"
                        + " following container: 1a2b' >&2; exit 2 ;;");
        final PodmanUnit unit = new PodmanUnit(session());

        assertThatThrownBy(unit::removeDatabase)
                .as("the removal's failure")
                .hasMessageContaining("exited 2")
                .hasMessageContaining("is being used by the following container: 1a2b");
    }

    @Test
    @DisplayName("A secret a run was given and repeats is withheld from what it said")
    void aSecretARunRepeatsIsWithheld() throws Exception {
        standIn(
                dir.resolve("bin").resolve("podman"),
                "podman",
                "run*) echo \"reset failed for password $RESET_PASSWORD\" >&2; exit 3 ;;");

        final Ran ran =
                UserSession.of(session())
                        .run(
                                List.of("podman", "run"),
                                Map.of("RESET_PASSWORD", "q9-marker-71aa"),
                                java.time.Duration.ofSeconds(30),
                                List.of("q9-marker-71aa"));

        assertThat(ran.failure())
                .as("what the run said")
                .isEqualTo("exited 3: reset failed for password <withheld>");
    }

    @Test
    @DisplayName("Output with no line end, cut through a secret, shows no piece of it")
    void aLongLineCutThroughASecretShowsNoPiece() throws Exception {
        standIn(
                dir.resolve("bin").resolve("podman"),
                "podman",
                "run*) y=; i=0; while [ $i -lt 2040 ]; do y=\"${y}y\"; i=$((i+1)); done;"
                        + " printf 'x%s%s' \"$RESET_PASSWORD\" \"$y\" >&2; exit 3 ;;");

        final Ran ran = run("password-marker-0123456789");

        assertThat(ran.failure())
                .as("what the run said")
                .startsWith("exited 3: (earlier output cut)")
                .doesNotContain("3456789");
    }

    @Test
    @DisplayName("A secret with a control character inside it is withheld all the same")
    void aSecretBrokenByAControlIsWithheld() throws Exception {
        standIn(
                dir.resolve("bin").resolve("podman"),
                "podman",
                "run*) printf 'reset with %s\\033[0m%s\\n' \"${RESET_PASSWORD%%-*}\""
                        + " \"-${RESET_PASSWORD#*-}\" >&2; exit 3 ;;");

        final Ran ran = run("password-marker71aa");

        assertThat(ran.failure()).as("what the run said").doesNotContain("marker71aa");
    }

    @Test
    @DisplayName("A line holding a piece of a secret is withheld whole")
    void aPieceOfASecretIsWithheld() throws Exception {
        standIn(
                dir.resolve("bin").resolve("podman"),
                "podman",
                "run*) echo \"reset with ${RESET_PASSWORD%????}...\" >&2; exit 3 ;;");

        final Ran ran = run("password-marker-71aa");

        assertThat(ran.failure()).as("what the run said").doesNotContain("password-marker");
    }

    @Test
    @DisplayName("A run that does not end says what it wrote before it was stopped")
    void aRunThatDoesNotEndSaysWhatItWrote() throws Exception {
        standIn(
                dir.resolve("bin").resolve("podman"),
                "podman",
                "run*) echo 'stuck in step 3' >&2; while :; do :; done ;;");

        assertThatThrownBy(
                        () ->
                                UserSession.of(session())
                                        .run(
                                                List.of("podman", "run"),
                                                Map.of(),
                                                java.time.Duration.ofSeconds(1),
                                                List.of()))
                .as("the run given up")
                .hasMessageContaining("did not end")
                .hasMessageContaining("stuck in step 3");
    }

    @Test
    @DisplayName("A registration token that cannot be read fails loudly, never unwithheld")
    void anUnreadableTokenFails() throws Exception {
        final Map<String, String> env = session();
        Files.createDirectories(HomeserverToken.file(env));

        assertThatThrownBy(() -> UserSession.withheld(env, List.of()))
                .as("a token that is there but cannot be read")
                .isInstanceOf(Failure.class);
    }

    /** One {@code podman run} of the stand-in, given {@code password} and told to withhold it. */
    private Ran run(final String password) throws Exception {
        return UserSession.of(session())
                .run(
                        List.of("podman", "run"),
                        Map.of("RESET_PASSWORD", password),
                        java.time.Duration.ofSeconds(30),
                        List.of(password));
    }

    @Test
    @DisplayName("A clear whose systemctl cannot answer ends 78 with its words, disabling nothing")
    void aClearWhoseSystemctlFailsEndsLoudly() throws Exception {
        standIn(
                dir.resolve("bin").resolve("systemctl"),
                "systemctl",
                "*LoadState*) echo 'Failed to connect to bus: No such file or directory' >&2;"
                        + " exit 1 ;;");

        final int exit = clear(session());

        assertThat(exit).as("refused, said: %s", said()).isEqualTo(Exit.CONFIG);
        assertThat(said()).as("why").contains("exited 1", "Failed to connect to bus");
        assertThat(launched())
                .as("commands launched")
                .noneMatch(line -> line.contains("disable") || line.contains("volume rm"));
    }

    @Test
    @DisplayName("Whether the unit is installed is never answered by a systemctl that failed")
    void installedFailsWhenSystemctlFails() throws Exception {
        standIn(
                dir.resolve("bin").resolve("systemctl"),
                "systemctl",
                "*LoadState*) echo 'Failed to connect to bus: No such file or directory' >&2;"
                        + " exit 1 ;;");
        final PodmanUnit unit = new PodmanUnit(session());

        assertThatThrownBy(unit::installed)
                .as("the question that could not be asked")
                .hasMessageContaining("exited 1")
                .hasMessageContaining("Failed to connect to bus");
    }

    @Test
    @DisplayName("A state that cannot be read without a session says why")
    void aStateWithoutASessionSaysWhy() {
        final PodmanUnit unit = new PodmanUnit(environment());

        assertThat(unit.state())
                .as("the state the startup diagnostic names")
                .isEqualTo(
                        "unknown: the account's own homeserver needs the account's user session:"
                                + " XDG_RUNTIME_DIR is not set to an absolute path");
    }

    @Test
    @DisplayName("A homeserver run that does not end has its container removed before going on")
    void aRunThatDoesNotEndHasItsContainerRemoved() throws Exception {
        standIn(
                dir.resolve("bin").resolve("systemctl"),
                "systemctl",
                "*LoadState*) echo loaded ;; \"--user cat\"*) echo"
                        + " 'Image=ghcr.io/example/tuwunel@sha256:"
                        + "0".repeat(64)
                        + "' ;;");
        standIn(dir.resolve("bin").resolve("podman"), "podman", "run*) while :; do :; done ;;");
        final PodmanUnit unit = new PodmanUnit(session());

        assertThatThrownBy(
                        () ->
                                unit.runOnce(
                                        List.of("--execute", "server shutdown"),
                                        Map.of(),
                                        List.of(),
                                        java.time.Duration.ofSeconds(1)))
                .as("the run given up")
                .hasMessageContaining("did not end")
                .hasMessageContaining("its container is gone");
        try (var left = Files.list(dir.resolve("runtime"))) {
            assertThat(left.map(Path::toString))
                    .as("the run's id file, removed")
                    .noneMatch(name -> name.endsWith(".cid"));
        }
        final String cid =
                launched().stream()
                        .filter(line -> line.startsWith("podman run "))
                        .findFirst()
                        .orElseThrow()
                        .replaceAll(".*(--cidfile=\\S+).*", "$1");
        assertThat(launched())
                .as("the commands launched, the run's container by the id file it was given")
                .contains("podman rm -f -i --time 0 " + cid + " runtime=" + dir.resolve("runtime"));
    }

    @Test
    @DisplayName("An interrupted homeserver run still has its container removed")
    void anInterruptedRunHasItsContainerRemoved() throws Exception {
        standIn(
                dir.resolve("bin").resolve("systemctl"),
                "systemctl",
                "*LoadState*) echo loaded ;; \"--user cat\"*) echo"
                        + " 'Image=ghcr.io/example/tuwunel@sha256:"
                        + "0".repeat(64)
                        + "' ;;");
        standIn(dir.resolve("bin").resolve("podman"), "podman", "run*) while :; do :; done ;;");
        final PodmanUnit unit = new PodmanUnit(session());

        final Thread running = Thread.currentThread();
        // While the run loops: an interrupt before it would end the unit's own questions first.
        Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                Thread.sleep(2000);
                            } catch (final InterruptedException ex) {
                                return;
                            }
                            running.interrupt();
                        });
        final Throwable thrown =
                catchThrowable(
                        () ->
                                unit.runOnce(
                                        List.of("--execute", "server shutdown"),
                                        Map.of(),
                                        List.of(),
                                        java.time.Duration.ofSeconds(30)));
        final boolean stillInterrupted = Thread.interrupted();

        assertThat(thrown)
                .as("the interrupted run")
                .hasMessageContaining("interrupted")
                .hasMessageContaining("its container is gone");
        assertThat(stillInterrupted).as("the interrupt kept for the caller").isTrue();
    }

    @Test
    @DisplayName("A unit systemctl does not know reads as not installed, and a clear goes on")
    void aUnitNotFoundIsNotInstalled() throws Exception {
        standIn(
                dir.resolve("bin").resolve("systemctl"),
                "systemctl",
                "*LoadState*) echo not-found ;;");

        assertThat(new PodmanUnit(session()).installed()).as("installed").isFalse();
        assertThat(clear(session())).as("the clear, said: %s", said()).isZero();
    }

    @Test
    @DisplayName("A state with systemctl off the PATH says so, and shows no PATH entry")
    void aStateWithoutSystemctlSaysWhy() throws Exception {
        final Map<String, String> env = session();
        env.put("PATH", dir.resolve("elsewhere-path-marker").toString());

        assertThat(new PodmanUnit(env).state())
                .as("the state the startup diagnostic names")
                .isEqualTo("unknown: systemctl is not on the PATH the verb was given");
    }

    /** The test's environment with a user session of its own. */
    private Map<String, String> session() throws IOException {
        final Map<String, String> env = environment();
        env.put("XDG_RUNTIME_DIR", Files.createDirectories(dir.resolve("runtime")).toString());
        return env;
    }

    /**
     * No session, a PATH of stand-ins only, and every place of the account in the test's folder.
     */
    private Map<String, String> environment() {
        final Map<String, String> env = new HashMap<>();
        env.put("PATH", dir.resolve("bin").toString());
        env.put("HOME", dir.resolve("home").toString());
        env.put("XDG_CONFIG_HOME", dir.resolve("config").toString());
        env.put("XDG_DATA_HOME", dir.resolve("data").toString());
        env.put("XDG_STATE_HOME", dir.resolve("state").toString());
        env.put("XDG_CACHE_HOME", dir.resolve("cache").toString());
        return env;
    }

    private int clear(final Map<String, String> env) {
        return Main.run(
                new String[] {"clear"},
                env,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String said() {
        return out.toString(StandardCharsets.UTF_8) + err.toString(StandardCharsets.UTF_8);
    }

    private List<String> launched() throws IOException {
        return Files.exists(calls) ? Files.readAllLines(calls, StandardCharsets.UTF_8) : List.of();
    }

    /**
     * A script that notes its arguments and the session it ran in, and answers as {@code cases}.
     */
    private void standIn(final Path script, final String name, final String cases)
            throws IOException {
        Files.writeString(
                script,
                "#!/bin/sh\n"
                        + "echo \""
                        + name
                        + " $* runtime=$XDG_RUNTIME_DIR\" >> '"
                        + calls
                        + "'\n"
                        + "case \"$*\" in "
                        + cases
                        + " *) ;; esac\n"
                        + "exit 0\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
    }
}
