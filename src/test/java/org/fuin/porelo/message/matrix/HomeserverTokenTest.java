package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The command {@code homeserver-token}: its usage, and the places it finds in the environment. */
class HomeserverTokenTest {

    @TempDir private Path home;

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    private int run(final Map<String, String> env, final String... args) {
        final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        final String[] all = new String[args.length + 1];
        all[0] = "homeserver-token";
        System.arraycopy(args, 0, all, 1, args.length);
        return Main.run(all, env, err, err);
    }

    private Path token() {
        return home.resolve(".config/porelo/matrix/tokens/registration-token");
    }

    /** Harm guarded: an argument the unit never passes is ignored and taken for something meant. */
    @Test
    @DisplayName("An argument is a usage error, and nothing is made")
    void anArgumentIsAUsageError() {
        assertThat(run(Map.of("HOME", home.toString()), "again")).isEqualTo(Exit.USAGE);
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).contains("usage: homeserver-token");
        assertThat(home).isEmptyDirectory();
    }

    @Test
    @DisplayName("Under HOME it makes the token, the environment file and the backups directory")
    void underHomeItMakesWhatTheUnitMounts() {
        assertThat(run(Map.of("HOME", home.toString())))
                .as(errBytes.toString(StandardCharsets.UTF_8))
                .isEqualTo(Exit.OK);

        assertThat(token()).isRegularFile();
        assertThat(home.resolve(".config/porelo/matrix").resolve(HomeserverToken.TLS_ENV))
                .isEmptyFile();
        assertThat(home.resolve(".local/state/porelo/matrix/backups")).isDirectory();
    }

    @Test
    @DisplayName("XDG_CONFIG_HOME is where it goes when it is set")
    void followsXdgConfigHome() {
        final Path config = home.resolve("elsewhere");

        assertThat(run(Map.of("HOME", home.toString(), "XDG_CONFIG_HOME", config.toString())))
                .isEqualTo(Exit.OK);

        assertThat(config.resolve("porelo/matrix/tokens/registration-token")).isRegularFile();
        assertThat(token()).doesNotExist();
    }

    /** Harm guarded: the gate's socket directory is left for the unit to make, open to others. */
    @Test
    @DisplayName("XDG_RUNTIME_DIR names where the gate's socket directory is made")
    void followsXdgRuntimeDir() throws Exception {
        final Map<String, String> env =
                Map.of(
                        "HOME",
                        home.toString(),
                        "XDG_RUNTIME_DIR",
                        home.resolve("runtime").toString());

        assertThat(run(env)).as(errBytes.toString(StandardCharsets.UTF_8)).isEqualTo(Exit.OK);

        assertThat(Files.getPosixFilePermissions(GateFiles.runtime(env)))
                .isEqualTo(PosixFilePermissions.fromString("rwx------"));
    }

    /** Harm guarded: a gate's homeserver started without its private socket listens on TCP. */
    @Test
    @DisplayName("homeserver.conf in gate mode names the private socket in the environment file")
    void gateModeComesFromTheConfiguration() throws Exception {
        final Path conf = home.resolve(".config/porelo/matrix/homeserver.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, GateFiles.MODE + "=1\n");

        assertThat(
                        run(
                                Map.of(
                                        "HOME",
                                        home.toString(),
                                        "XDG_RUNTIME_DIR",
                                        home.resolve("runtime").toString())))
                .as(errBytes.toString(StandardCharsets.UTF_8))
                .isEqualTo(Exit.OK);

        assertThat(conf.resolveSibling(HomeserverToken.TLS_ENV))
                .content()
                .contains("TUWUNEL_UNIX_SOCKET_PATH=/gate/homeserver.sock");
    }

    @Test
    @DisplayName("Without HOME or XDG_CONFIG_HOME there is nowhere to put it: 78")
    void nowhereToPutIt() {
        assertThat(run(Map.of())).isEqualTo(Exit.CONFIG);
    }
}
