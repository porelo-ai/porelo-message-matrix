package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatePreparationTest {
    @TempDir private Path dir;

    /** Harm guarded: a host mode still exposes TCP or cannot start its private socket listener. */
    @Test
    void preparationKeepsOtherSettingsAndIsIdempotentBeforeStartup() throws Exception {
        final Map<String, String> env =
                Map.of(
                        "XDG_STATE_HOME",
                        dir.resolve("state").toString(),
                        "XDG_CONFIG_HOME",
                        dir.resolve("config").toString(),
                        "XDG_RUNTIME_DIR",
                        dir.resolve("runtime").toString());
        final Path conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "# a setting to keep\nPORELO_MATRIX_PORT=18008\n");
        final var bytes = new ByteArrayOutputStream();
        final var out = new PrintStream(bytes);
        final var err = new ByteArrayOutputStream();
        assertThat(Main.run(new String[] {"gate", "--prepare"}, env, out, new PrintStream(err)))
                .as("prepare without a running homeserver")
                .isZero();
        assertThat(err.toString()).as("why there is none yet").contains("has no socket yet");
        assertThat(
                        MatrixClient.JSON
                                .readTree(bytes.toString())
                                .path("administrator")
                                .asBoolean(true))
                .as("administrator waits for the socket")
                .isFalse();
        assertThat(Files.readString(conf))
                .as("unrelated configuration survives")
                .contains(
                        "# a setting to keep\nPORELO_MATRIX_PORT=18008\n",
                        "PORELO_MATRIX_GATE=1\n",
                        "PORELO_MATRIX_INNER_PORT=8009\n");
        final var modified = Files.getLastModifiedTime(conf);
        bytes.reset();
        assertThat(Main.run(new String[] {"gate", "--prepare"}, env, out, out))
                .as("repeat")
                .isZero();
        assertThat(Files.getLastModifiedTime(conf)).as("no repeated rewrite").isEqualTo(modified);
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(GateFiles.directory(env))))
                .as("only the homeserver account enters")
                .isEqualTo("rwx------");
        assertThat(Main.run(new String[] {"homeserver-token"}, env, out, out))
                .as("unit preparation")
                .isZero();
        assertThat(Files.readString(conf.getParent().resolve(HomeserverToken.TLS_ENV)))
                .as("only the private socket is added to the container environment")
                .isEqualTo(
                        "TUWUNEL_UNIX_SOCKET_PATH=/gate/homeserver.sock\nTUWUNEL_UNIX_SOCKET_PERMS=600\n");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(GateFiles.runtime(env))))
                .as("private mount")
                .isEqualTo("rwx------");
    }

    /**
     * Harm guarded: a gate prepared over a homeserver.conf that names gate mode with the open inner
     * port leaves the loopback port open beside the gate, where every local account reaches the
     * homeserver past every rule of the gate.
     */
    @Test
    void preparationClosesAPortConfiguredOpen() throws Exception {
        final Map<String, String> env = env();
        final Path conf =
                conf(
                        env,
                        "# a setting to keep\nPORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8008\n"
                                + "PORELO_MATRIX_PORT=18008\n");
        assertThat(GateFiles.portOpen(conf.getParent())).as("the port is open before").isTrue();
        final var bytes = new ByteArrayOutputStream();
        final var out = new PrintStream(bytes);

        assertThat(Main.run(new String[] {"gate", "--prepare"}, env, out, out))
                .as("prepared: %s", bytes)
                .isZero();

        assertThat(Files.readAllLines(conf))
                .as("gate mode with the port closed, the other settings kept")
                .containsExactly(
                        "# a setting to keep",
                        "PORELO_MATRIX_PORT=18008",
                        "PORELO_MATRIX_GATE=1",
                        "PORELO_MATRIX_INNER_PORT=8009");
        assertThat(bytes.toString()).as("the answer names no open port").doesNotContain("openPort");
        assertThat(GateFiles.portOpen(conf.getParent()))
                .as("still open while the running homeserver may publish the port it started with")
                .isTrue();
        assertThat(GateFiles.openPort(env))
                .as("so expel, hold and the feature refuse too")
                .isTrue();

        // The homeserver's unit runs this before it starts from the file as it now stands.
        assertThat(Main.run(new String[] {"homeserver-token"}, env, out, out))
                .as("the unit's step before the start: %s", bytes)
                .isZero();

        assertThat(GateFiles.portOpen(conf.getParent())).as("closed once it started").isFalse();
        assertThat(GateFiles.openPort(env)).as("closed for expel, hold and the feature").isFalse();
    }

    /**
     * Harm guarded: a preparation that finds the port closed already has the gate refuse every
     * caller until a restart nobody needs.
     */
    @Test
    void preparationOverAClosedPortLeavesItClosed() throws Exception {
        final Map<String, String> env = env();
        final Path conf = conf(env, "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8009\n");
        final var bytes = new ByteArrayOutputStream();

        assertThat(
                        Main.run(
                                new String[] {"gate", "--prepare"},
                                env,
                                new PrintStream(bytes),
                                System.err))
                .as("prepared: %s", bytes)
                .isZero();

        assertThat(GateFiles.directory(env).resolve(GateFiles.PORT_CLOSING)).doesNotExist();
        assertThat(GateFiles.portOpen(conf.getParent())).isFalse();
    }

    /**
     * Harm guarded: gate mode whose file names no inner port, which the unit then publishes as the
     * homeserver's own, is taken as closed by expel, hold and the feature while the gate refuses.
     */
    @Test
    void gateModeWithoutAnInnerPortIsOpenForEveryCheck() throws Exception {
        final Map<String, String> env = env();
        final Path conf = conf(env, "PORELO_MATRIX_GATE=1\n");

        assertThat(GateFiles.portOpen(conf.getParent())).as("for the gate").isTrue();
        assertThat(GateFiles.openPort(env)).as("for expel, hold and the feature").isTrue();
    }

    /**
     * Harm guarded: a flag no preparation knows is passed over, and a preparation runs that its
     * caller did not ask for.
     */
    @Test
    void preparationWithTheAdoptFlagIsAUsageError() throws Exception {
        final Map<String, String> env = env();
        final String open = "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8008\n";
        final Path conf = conf(env, open);
        final var bytes = new ByteArrayOutputStream();
        final var out = new PrintStream(bytes);

        assertThat(Main.run(new String[] {"gate", "--prepare", "--adopt"}, env, out, out))
                .as("refused: %s", bytes)
                .isEqualTo(Exit.USAGE);

        assertThat(Files.readString(conf)).as("nothing written").isEqualTo(open);
        assertThat(GateFiles.directory(env)).as("no gate directory made").doesNotExist();
    }

    private Map<String, String> env() {
        return Map.of(
                "XDG_STATE_HOME",
                dir.resolve("state").toString(),
                "XDG_CONFIG_HOME",
                dir.resolve("config").toString(),
                "XDG_RUNTIME_DIR",
                dir.resolve("runtime").toString());
    }

    private static Path conf(final Map<String, String> env, final String text) throws Exception {
        final Path conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        Files.createDirectories(conf.getParent());
        return Files.writeString(conf, text);
    }

    /** Harm guarded: a manually started gate trusts stdin as an authenticated connection. */
    @Test
    void startupWithoutAnInheritedSocketIsRefused() {
        final var bytes = new ByteArrayOutputStream();
        final var out = new PrintStream(bytes);
        assertThat(Main.run(new String[] {"gate"}, Map.of(), out, out))
                .as("no authenticated inherited connection")
                .isEqualTo(78);
    }

    private Map<String, String> gateMode() throws Exception {
        final Map<String, String> env =
                Map.of(
                        "XDG_STATE_HOME", dir.resolve("state").toString(),
                        "XDG_CONFIG_HOME", dir.resolve("config").toString(),
                        "XDG_RUNTIME_DIR", dir.resolve("runtime").toString());
        final Path conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "PORELO_MATRIX_PORT=18008\n");
        assertThat(prepare(env)).isZero();
        return env;
    }

    private final ByteArrayOutputStream said = new ByteArrayOutputStream();

    private int prepare(final Map<String, String> env) {
        said.reset();
        return Main.run(
                new String[] {"gate", "--prepare"},
                env,
                new PrintStream(new ByteArrayOutputStream()),
                new PrintStream(said));
    }

    /** Harm guarded: a busy homeserver has the host replace a token that is right. */
    @Test
    void aBusyHomeserverIsNoLostAdministratorToken() throws Exception {
        final Map<String, String> env = gateMode();
        GateFiles.write(GateFiles.directory(env).resolve("admin-token"), "kept", false);
        try (FakeHomeserver homeserver = new FakeHomeserver();
                SocketBridge socket =
                        new SocketBridge(
                                GateFiles.runtime(env).resolve("homeserver.sock"), homeserver)) {
            homeserver.answer(200, "{}").answer(429, "{\"errcode\":\"M_LIMIT_EXCEEDED\"}", 2);
            assertThat(prepare(env)).as(said.toString()).isEqualTo(Exit.TEMPORARY);
            assertThat(said.toString()).contains("to wait 2 s").doesNotContain("restore");
        }
    }

    /** Harm guarded: after a preparation cut off, nobody learns how to get a working gate. */
    @Test
    void anAdministratorWithoutATokenIsNotTakenOverAndBothWaysOutAreNamed() throws Exception {
        final Map<String, String> env = gateMode();
        try (FakeHomeserver homeserver = new FakeHomeserver();
                SocketBridge socket =
                        new SocketBridge(
                                GateFiles.runtime(env).resolve("homeserver.sock"), homeserver)) {
            homeserver.answer(200, "{}").answer(400, "{\"errcode\":\"M_USER_IN_USE\"}");
            assertThat(prepare(env)).as(said.toString()).isEqualTo(Exit.CONFIG);
            assertThat(said.toString())
                    .contains("restore its original token", "begin with an empty homeserver");
            assertThat(homeserver.requests())
                    .as("nothing is registered or signed in")
                    .allMatch(request -> request.method().equals("GET"));
        }
    }
}
