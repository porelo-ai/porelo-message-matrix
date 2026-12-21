package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The {@code setup} verb's use case, called on its service with no stdin or stdout. */
class SetupServiceTest {

    @org.junit.jupiter.api.io.TempDir private java.nio.file.Path dir;

    private Map<String, String> account() {
        return Map.of("HOME", dir.toString(), "XDG_CONFIG_HOME", dir.resolve("config").toString());
    }

    /** What the verb's service answers, written as the entry point prints it. */
    private String out(final String settings, final Map<String, String> env, final String... args)
            throws Failure {
        return LifecycleServices.out(settings, env, new PodmanUnit(Map.of()), args);
    }

    /** The reason a person reads, so a refusal is told from another that answers the same code. */
    private String reason(
            final String settings, final Map<String, String> env, final String... args) {
        try {
            LifecycleServices.out(settings, env, new PodmanUnit(Map.of()), args);
            return "";
        } catch (final Failure failure) {
            return failure.exitCode() + " " + failure.getMessage();
        }
    }

    private int exit(final String settings, final Map<String, String> env, final String... args) {
        try {
            LifecycleServices.out(settings, env, new PodmanUnit(Map.of()), args);
            return Exit.OK;
        } catch (final Failure failure) {
            return failure.exitCode();
        }
    }

    /**
     * Harm guarded: a task started on a host while the gate's socket is down, or while its account
     * cannot open it, is made anyway and reports into no room; a 75 naming the socket and the cause
     * lets the start stop and say why.
     */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "setup through a gate's socket that is down, or that the account cannot open, ends 75 naming it")
    void setupThroughASocketNotReachedIsTemporary(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {
        final java.nio.file.Path down = dir.resolve("down.sock");
        final java.nio.file.Path closed = dir.resolve("closed.sock");
        final Map<String, String> env =
                Map.of(
                        "XDG_STATE_HOME",
                        dir.resolve("state").toString(),
                        "PORELO_MATRIX_LOGIN",
                        "hosta");
        try (java.nio.channels.ServerSocketChannel listener =
                java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)) {
            listener.bind(java.net.UnixDomainSocketAddress.of(closed));
            java.nio.file.Files.setPosixFilePermissions(closed, java.util.Set.of());

            final List<String> causes = new java.util.ArrayList<>();
            for (final java.nio.file.Path socket : List.of(down, closed)) {
                final String reason =
                        reason(
                                "{\"homeserver\":\"unix:" + socket + "\"}",
                                env,
                                "setup",
                                "--project",
                                "demo",
                                "--conversation",
                                "c",
                                "--login",
                                "hosta");
                assertThat(reason)
                        .as(
                                "%s: a socket not reached is temporary, and named",
                                socket.getFileName())
                        .startsWith(Exit.TEMPORARY + " ")
                        .contains("unix:" + socket + " not reachable: ");
                causes.add(reason.substring(reason.indexOf("not reachable: ")));
            }
            // The system's own words, in its language: a missing socket and a missing grant differ.
            assertThat(causes.getLast())
                    .as("a socket the account cannot open names another cause than a missing one")
                    .isNotEqualTo(causes.getFirst());
        }
    }

    /** Harm guarded: a project's room is looked for in a room the settings name elsewhere. */
    @Test
    @org.junit.jupiter.api.DisplayName("setup with a room in the settings is refused")
    void setupWithARoomButNoHomeserverIsRefused() {
        assertThat(reason("{\"room\":\"#p:example.org\"}", account(), "setup", "--project", "demo"))
                .startsWith(Exit.CONFIG + " ");
    }

    /**
     * Harm guarded: setup with no conversation sends the tokens Porelo kept from the machine's gate
     * to the account's own homeserver, or starts it for them.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"http://gate.localhost:1", "unix:/run/gate-sample/client.sock"})
    @org.junit.jupiter.api.DisplayName(
            "setup with no conversation where the kept homeserver is the gate ends 78, starting nothing")
    void setupOnAKeptGateNeedsAConversation(final String kept) {
        final List<String> calls = new java.util.ArrayList<>();
        final Unit recording =
                (Unit)
                        java.lang.reflect.Proxy.newProxyInstance(
                                Unit.class.getClassLoader(),
                                new Class<?>[] {Unit.class},
                                (proxy, method, args) -> {
                                    calls.add(method.getName());
                                    throw new IllegalStateException("no unit is asked");
                                });
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put(Config.HOMESERVER, kept);
        env.put(Config.ADMIN_TOKEN, "admin-token");
        String reason;
        try {
            LifecycleServices.out("{}", env, recording, "setup", "--project", "demo");
            reason = "";
        } catch (final Failure failure) {
            reason = failure.exitCode() + " " + failure.getMessage();
        } catch (final RuntimeException ex) {
            reason = ex.toString();
        }

        assertThat(reason).startsWith(Exit.CONFIG + " ").contains("serves only a conversation");
        assertThat(calls).as("no homeserver is looked at or started").isEmpty();
    }
}
