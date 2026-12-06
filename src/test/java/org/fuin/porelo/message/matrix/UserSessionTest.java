package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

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
