package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Account clear with isolated stand-in commands. */
class HomeserverClearTest {

    @TempDir private Path dir;

    /** Harm guarded: Porelo's account clear must not leave its homeserver and secrets behind. */
    @Test
    void accountClearTakesTheMachineName() throws Exception {
        prepareAccountClear();
        final Transport.Result plain = clearAccount(List.of());
        assertAccountCleared(plain);

        prepareAccountClear();
        final Transport.Result named = clearAccount(List.of("--login", "node-1"));
        assertAccountCleared(named);
        assertThat(named.out())
                .as("the login changes no account-level answer")
                .isEqualTo(plain.out());
    }

    /** Harm guarded: malformed account clear arguments must not delete an account's data. */
    @Test
    void invalidAccountClearTouchesNothing() throws Exception {
        prepareAccountClear();
        for (final List<String> args :
                List.of(
                        List.of("--login", "a b"),
                        List.of("--task", "t"),
                        List.of("--login"),
                        List.of("--login", "node-1", "--task", "t"),
                        List.of("--login", "node-1", "--login", "node-2"))) {
            final Transport.Result result = clearAccount(args);
            assertThat(result.exit())
                    .as("invalid account clear: %s", args)
                    .isEqualTo(args.equals(List.of("--login", "a b")) ? Exit.CONFIG : Exit.USAGE);
            for (final String file : accountFiles()) {
                assertThat(dir.resolve(file))
                        .as("%s remains after %s", file, args)
                        .hasContent("kept");
            }
            assertThat(dir.resolve("calls"))
                    .as("no unit or database command for %s", args)
                    .doesNotExist();
        }
    }

    /**
     * Harm guarded: a project's clear must never be taken for the account's, which deletes it all.
     */
    @Test
    void aProjectClearNamingItsMachineLeavesTheAccountAlone() throws Exception {
        prepareAccountClear();
        clearAccount(List.of("--project", "p", "--login", "node-1"));
        for (final String file : accountFiles()) {
            assertThat(dir.resolve(file))
                    .as("%s remains after a project's clear", file)
                    .hasContent("kept");
        }
    }

    private static List<String> accountFiles() {
        return List.of(
                "active",
                "enabled",
                "database",
                "config/porelo/matrix/homeserver.conf",
                "config/porelo/matrix/tokens/registration-token",
                "state/porelo/transports/matrix/abc.since",
                "state/porelo/transports/matrix/room/abc.since",
                "state/porelo/matrix/backups/database/meta/3",
                "config/porelo/matrix/tls.env",
                "config/porelo/matrix/expelled-logins/bob",
                "config/porelo/matrix/gate/admin-token",
                "config/porelo/matrix/gate/login-tokens/abc",
                "runtime/porelo-matrix-gate/homeserver.sock",
                "config/porelo/matrix/ca.key",
                "config/porelo/matrix/tls/server.key",
                "config/porelo/matrix/machine-tokens/node-1",
                "config/systemd/user/porelo-matrix-homeserver-vpn.socket.d/publish.conf");
    }

    private void prepareAccountClear() throws IOException {
        for (final String file : accountFiles()) {
            final Path path = dir.resolve(file);
            Files.createDirectories(path.getParent());
            Files.writeString(path, "kept");
        }
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        final Path systemctl = bin.resolve("systemctl");
        Files.writeString(
                systemctl,
                """
                #!/bin/sh
                echo systemctl >> "$HOME/calls"
                case "$*" in
                  '--user show porelo-matrix-homeserver -p LoadState --value') echo loaded ;;
                  '--user is-enabled -q porelo-matrix-homeserver') [ -f "$HOME/enabled" ] ;;
                  '--user is-active -q porelo-matrix-homeserver') [ -f "$HOME/active" ] ;;
                  '--user disable --now porelo-matrix-homeserver') /bin/rm -f "$HOME/active" "$HOME/enabled" ;;
                  *) exit 99 ;;
                esac
                """);
        final Path podman = bin.resolve("podman");
        Files.writeString(
                podman,
                """
                #!/bin/sh
                echo podman >> "$HOME/calls"
                case "$*" in
                  'volume exists porelo-matrix-homeserver') [ -f "$HOME/database" ] ;;
                  'volume rm -f porelo-matrix-homeserver') /bin/rm -f "$HOME/database" ;;
                  *) exit 99 ;;
                esac
                """);
        for (final Path command : List.of(systemctl, podman)) {
            Files.setPosixFilePermissions(command, PosixFilePermissions.fromString("rwx------"));
        }
    }

    private void assertAccountCleared(final Transport.Result result) {
        assertThat(result.exit()).as("account clear: %s", result.err()).isEqualTo(Exit.OK);
        for (final String file : accountFiles()) {
            assertThat(dir.resolve(file)).as("account clear removes %s", file).doesNotExist();
        }
    }

    private Transport.Result clearAccount(final List<String> args) throws Exception {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("surefire.test.class.path"),
                                ClearAccount.class.getName(),
                                "clear"));
        command.addAll(args);
        final Path out = dir.resolve("clear.out");
        final Path err = dir.resolve("clear.err");
        final ProcessBuilder builder =
                new ProcessBuilder(command)
                        .redirectOutput(out.toFile())
                        .redirectError(err.toFile());
        builder.environment().clear();
        builder.environment()
                .putAll(
                        Map.of(
                                "PATH",
                                dir.resolve("bin").toString(),
                                "HOME",
                                dir.toString(),
                                "XDG_CONFIG_HOME",
                                dir.resolve("config").toString(),
                                "XDG_STATE_HOME",
                                dir.resolve("state").toString(),
                                "XDG_RUNTIME_DIR",
                                dir.resolve("runtime").toString()));
        final Process process = builder.start();
        // A project's clear reads its settings from standard input; an open one would hold it.
        process.getOutputStream().close();
        try {
            assertThat(process.waitFor(15, TimeUnit.SECONDS))
                    .as("account clear ends within 15 s")
                    .isTrue();
            return new Transport.Result(
                    process.exitValue(), Files.readString(out), Files.readString(err));
        } finally {
            process.destroyForcibly();
        }
    }

    /**
     * Runs the CLI with isolated stand-in commands, without changing the test JVM's environment.
     */
    public static final class ClearAccount {

        private ClearAccount() {}

        /** Runs the same entry point Porelo's invocation reaches. */
        public static void main(final String[] args) {
            System.exit(Main.run(args, System.getenv(), System.in, System.out, System.err));
        }
    }
}
