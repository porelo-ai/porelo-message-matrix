package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The command {@code expel}: its input, the homeserver it reaches, and the answer it prints. */
class ExpelTest {

    /**
     * Harm guarded: expel reaches a homeserver of the account's own where none stands behind the
     * gate, or asks the account's own unit.
     */
    @Test
    void expelWithoutTheGateIsRefusedBeforeAnyHomeserver() throws Exception {
        final var env =
                Map.of("XDG_CONFIG_HOME", dir.toString(), Config.ADMIN_TOKEN, "fixture-token");
        final Path conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "PORELO_MATRIX_PORT=8123\n");
        final List<String> calls = new java.util.ArrayList<>();
        final Unit unit =
                new KeepTest.StandIn() {
                    @Override
                    public boolean installed() {
                        calls.add("installed");
                        return false;
                    }
                };
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                Expel.run(
                                        List.of("bob"),
                                        env,
                                        new PrintStream(PrintStream.nullOutputStream()),
                                        unit,
                                        System.err))
                .as("no gate line, no homeserver to expel on")
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode())
                                    .as("refused as configuration")
                                    .isEqualTo(Exit.CONFIG);
                            assertThat(failure.getMessage())
                                    .as("the refusal names the gate")
                                    .contains("behind its gate", "gate --prepare");
                        });
        assertThat(calls).as("no unit was asked").isEmpty();
    }

    /**
     * Harm guarded: a gate configured with the loopback port open is taken as a gate, so the
     * holder, expel and every guarded verb act on a homeserver every local account reaches past the
     * gate's rules.
     */
    @Test
    void aGateWithTheLoopbackPortOpenIsRefused() throws Exception {
        final Map<String, String> env = Map.of("XDG_CONFIG_HOME", dir.toString());
        final Path conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8008\n");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Expel.gated(env))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode()).as("78").isEqualTo(Exit.CONFIG);
                            assertThat(failure.getMessage()).isEqualTo(Expel.OPEN_PORT);
                        });

        Files.writeString(conf, "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8009\n");
        assertThat(Expel.gated(env)).as("the same gate with the port closed").isTrue();
    }

    @TempDir private Path dir;

    /** Harm guarded: the helper reads another answer than the contracted one, keys in order. */
    @Test
    void theAnswerIsPrintedWithItsContractedKeys() {
        assertThat(
                        Expel.json(
                                        new ExpelService.Answer(
                                                "bob",
                                                true,
                                                List.of(
                                                        "@porelo.bob:example.org",
                                                        "@bob:example.org")))
                                .toString())
                .isEqualTo(
                        "{\"login\":\"bob\",\"known\":true,"
                                + "\"expelled\":[\"@porelo.bob:example.org\",\"@bob:example.org\"]}");
    }

    /** Harm guarded: expel acts with whatever token it finds, or with none. */
    @Test
    void withoutTheTokenItIsRefusedBeforeAnyHomeserver() {
        final ByteArrayOutputStream error = new ByteArrayOutputStream();
        final int exit =
                Main.run(
                        new String[] {"expel", "bob"},
                        Map.of("XDG_CONFIG_HOME", dir.toString()),
                        new java.io.ByteArrayInputStream(
                                "{\"secrets\":{}}".getBytes(StandardCharsets.UTF_8)),
                        new PrintStream(PrintStream.nullOutputStream()),
                        new PrintStream(error, true, StandardCharsets.UTF_8));
        assertThat(exit).isEqualTo(Exit.CONFIG);
        assertThat(error.toString(StandardCharsets.UTF_8)).contains("administrator's token");
        assertThat(dir).as("nothing of a homeserver was made").isEmptyDirectory();
    }

    /** Harm guarded: a second login, or none, is taken for the one meant. */
    @Test
    void anythingButOneLoginIsAUsageError() {
        final ByteArrayOutputStream error = new ByteArrayOutputStream();
        final int exit =
                Main.run(
                        new String[] {"expel", "bob", "alice"},
                        Map.of(),
                        new PrintStream(PrintStream.nullOutputStream()),
                        new PrintStream(error, true, StandardCharsets.UTF_8));
        assertThat(exit).isEqualTo(Exit.USAGE);
        assertThat(error.toString(StandardCharsets.UTF_8)).contains("usage: expel <login>");
    }

    /**
     * Harm guarded: a homeserver behind the gate that died and left its socket answers 78, so the
     * host's helper gives up on a purge it should retry and blames the administrator's token.
     */
    @Test
    void expelBehindTheGateSaysTryAgainWhileTheHomeserverDoesNotAnswer() throws Exception {
        final Map<String, String> env =
                Map.of(
                        "XDG_CONFIG_HOME",
                        dir.resolve("config").toString(),
                        "XDG_RUNTIME_DIR",
                        dir.resolve("runtime").toString(),
                        Config.ADMIN_TOKEN,
                        "admin-token");
        final Path conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8009\n");
        final Path runtime = GateFiles.runtime(env);
        Files.createDirectories(runtime);
        Files.setPosixFilePermissions(runtime, PosixFilePermissions.fromString("rwx------"));
        final Path socket = runtime.resolve("homeserver.sock");
        try (var listener =
                java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)) {
            listener.bind(java.net.UnixDomainSocketAddress.of(socket));
        }
        Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"));

        final Failure failure =
                org.assertj.core.api.Assertions.catchThrowableOfType(
                        Failure.class,
                        () ->
                                Expel.run(
                                        List.of("bob"),
                                        env,
                                        new PrintStream(PrintStream.nullOutputStream()),
                                        new KeepTest.StandIn(),
                                        System.err));

        assertThat(failure).as("expel fails while nothing listens on the socket").isNotNull();
        assertThat(failure.exitCode())
                .as(
                        "a homeserver that does not answer is worth another try: %s",
                        failure.getMessage())
                .isEqualTo(Exit.TEMPORARY);
    }

    /** Harm guarded: a malformed login deactivates accounts of another person. */
    @ParameterizedTest
    @ValueSource(
            strings = {"bob.dev", "Bob", "porelo", "porelo-x", "a12345678901234567890123456789012"})
    void expelRefusesInvalidLogins(final String login) {
        final ByteArrayOutputStream error = new ByteArrayOutputStream();
        final int exit =
                Main.run(
                        new String[] {"expel", login},
                        Map.of(),
                        new PrintStream(PrintStream.nullOutputStream()),
                        new PrintStream(error, true, StandardCharsets.UTF_8));
        assertThat(exit)
                .as("invalid login '%s' cannot expel anybody", login)
                .isEqualTo(Exit.CONFIG);
        assertThat(error.toString(StandardCharsets.UTF_8))
                .as("the refusal names the login rule")
                .contains("login", "lower-case", "32", "porelo");
    }
}
