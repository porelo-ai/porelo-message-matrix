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
        return LifecycleServices.out(settings, env, args);
    }

    /** The reason a person reads, so a refusal is told from another that answers the same code. */
    private String reason(
            final String settings, final Map<String, String> env, final String... args) {
        try {
            LifecycleServices.out(settings, env, args);
            return "";
        } catch (final Failure failure) {
            return failure.exitCode() + " " + failure.getMessage();
        }
    }

    private int exit(final String settings, final Map<String, String> env, final String... args) {
        try {
            LifecycleServices.out(settings, env, args);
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

    /** Harm guarded: a room in the settings is taken for the conversation's, or ignored. */
    @Test
    @org.junit.jupiter.api.DisplayName("setup with a room in the settings is refused")
    void setupWithARoomInTheSettingsIsRefused() {
        assertThat(
                        reason(
                                "{\"room\":\"#p:example.org\"}",
                                account(),
                                "setup",
                                "--project",
                                "demo",
                                "--conversation",
                                "c"))
                .startsWith(Exit.CONFIG + " ");
    }

    /**
     * Harm guarded: setup with no conversation makes a project's room, or starts a homeserver of
     * the account's own for it.
     */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "setup with no conversation is a usage error, before anything is read")
    void setupNeedsAConversation() {
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put(Config.HOMESERVER, "unix:/run/gate-sample/client.sock");
        env.put(Config.ADMIN_TOKEN, "admin-token");

        assertThat(reason("{}", env, "setup", "--project", "demo"))
                .startsWith(Exit.USAGE + " usage: setup --project <project> --conversation <name>");
    }

    private static final Accounts.Session RELAY =
            new Accounts.Session("@porelo-relay-demo.ann:x", "relay-token");

    /** Where the relay's position, taken in {@code !old:x}, was before setup found it in these. */
    private java.nio.file.Path positionOnceIn(final String rooms) throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"joined_rooms\":[" + rooms + "]}");
            final MatrixClient nobody = homeserver.client("");
            final java.nio.file.Path position =
                    dir.resolve(PositionStore.key(nobody.config(), RELAY.userId()) + ".since");
            java.nio.file.Files.writeString(position, "s1\n!old:x\n");

            SetupService.forgetAPositionFromRoomsLeft(() -> dir, nobody, RELAY);

            assertThat(homeserver.requests())
                    .as("the relay's own rooms are asked for")
                    .extracting(FakeHomeserver.Request::authorization)
                    .containsExactly("Bearer relay-token");
            return position;
        }
    }

    /** Harm guarded: a relay back in a new room ends every poll with 78 at its old position. */
    @Test
    void aPositionOnlyInRoomsTheRelayLeftIsForgotten() throws Exception {
        assertThat(positionOnceIn("\"!new:x\"")).as("the position").doesNotExist();
    }

    /** Harm guarded: a setup run again reads a room from its start, each message once more. */
    @Test
    void aPositionInAJoinedRoomIsKept() throws Exception {
        assertThat(positionOnceIn("\"!new:x\",\"!old:x\"")).as("the position").exists();
    }
}
