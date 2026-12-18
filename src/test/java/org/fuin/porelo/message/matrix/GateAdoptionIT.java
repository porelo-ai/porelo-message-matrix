package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The gate put before a real homeserver that already stands in a person's account, and off it. */
class GateAdoptionIT {
    @TempDir private Path dir;

    private final Map<String, String> env = new HashMap<>();
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();
    private Path conf;
    private MatrixClient overPort;

    @BeforeEach
    void anAccountWithItsOwnPort() throws Exception {
        env.put("HOME", dir.resolve("home").toString());
        env.put("XDG_CONFIG_HOME", dir.resolve("config").toString());
        env.put("XDG_STATE_HOME", dir.resolve("state").toString());
        env.put("XDG_RUNTIME_DIR", dir.resolve("runtime").toString());
        conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        Files.createDirectories(conf.getParent());
        final int port;
        try (var free =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            port = free.getLocalPort();
        }
        Files.writeString(
                conf, "PORELO_MATRIX_PORT=" + port + "\nPORELO_MATRIX_SERVER_NAME=kept.example\n");
        overPort =
                new MatrixClient(
                        new Config(URI.create("http://127.0.0.1:" + port), "", null, true));
    }

    /**
     * Harm guarded: putting the gate before a person's homeserver ends the sessions Porelo and its
     * projects hold there, closes the port they use or loses a room, and the gate's way back leaves
     * the person locked out.
     */
    @Test
    @Timeout(240)
    void aStandingHomeserverKeepsItsSessionsItsRoomAndItsPortUnderTheGateAndAfterIt()
            throws Exception {
        final String before = Files.readString(conf);
        final Path binary = ProcessUnit.binary(Files.createDirectories(dir.resolve("bin")));
        try (ProcessUnit homeserver = new ProcessUnit(env, binary, dir.resolve("unit"))) {
            homeserver.start();
            awaitPort(homeserver);
            final String registration = HomeserverToken.registrationToken(env);
            final Accounts.Session admin =
                    Accounts.register(overPort, "porelo", Accounts.password(), registration);
            final Accounts.Session relay =
                    Accounts.register(
                            overPort, "porelo-relay-demo", Accounts.password(), registration);
            final String room =
                    overPort.as(admin.accessToken())
                            .post(
                                    "/_matrix/client/v3/createRoom",
                                    MatrixClient.JSON
                                            .createObjectNode()
                                            .put("preset", "private_chat")
                                            .put("room_alias_name", "porelo-demo"))
                            .path("room_id")
                            .asText();
            say(admin, room, "before");

            adopt(homeserver);
            assertThat(prepared()).as("no socket before the restart into gate mode").isFalse();
            homeserver.stop();
            homeserver.start();
            GateIT.awaitHomeserver(env, homeserver);
            adopt(homeserver);

            assertThat(prepared()).as("the gate has its administrator").isTrue();
            assertThat(homeserver.runs()).as("one run of the homeserver's own").isOne();
            assertThat(
                            MatrixClient.JSON
                                    .readTree(out.toString(StandardCharsets.UTF_8))
                                    .path("openPort")
                                    .asInt())
                    .as("the answer names the port left open beside the gate")
                    .isEqualTo(overPort.config().homeserver().getPort());
            final Path file = GateFiles.directory(env).resolve("admin-token");
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
                    .as("the token is the account's alone")
                    .isEqualTo("rw-------");
            final String token = GateFiles.readToken(file);
            assertThat(token).as("a session of the gate's own").isNotEqualTo(admin.accessToken());
            assertThat(out.toString(StandardCharsets.UTF_8) + err.toString(StandardCharsets.UTF_8))
                    .as("nothing printed holds the token")
                    .doesNotContain(token);
            final MatrixClient overSocket = new GateHomeserver(env).client("");
            assertThat(Accounts.whoami(overSocket.as(token)))
                    .as("whose session, under the server name kept")
                    .isEqualTo("@porelo:kept.example");
            stands(admin, relay, room);
            say(admin, room, "under the gate");

            final var written = Files.getLastModifiedTime(file);
            adopt(homeserver);
            assertThat(prepared()).as("repeated").isTrue();
            assertThat(homeserver.runs()).as("repeating runs nothing").isOne();
            assertThat(Files.getLastModifiedTime(file)).as("token kept").isEqualTo(written);

            // As an adoption leaves it that was cut off between its stop and its start.
            homeserver.stop();
            Files.delete(file);
            adopt(homeserver);
            assertThat(prepared()).as("a repeated call finishes the cut-off one").isTrue();
            assertThat(homeserver.active()).as("and the homeserver runs again").isTrue();
            stands(admin, relay, room);

            homeserver.stop();
            Files.writeString(conf, before);
            homeserver.start();
            awaitPort(homeserver);
            stands(admin, relay, room);
            assertThat(bodies(admin, room))
                    .as("the conversation, before and under the gate")
                    .contains("before", "under the gate");
        }
    }

    /** Harm guarded: without the flag an account that already exists is taken over. */
    @Test
    @Timeout(180)
    void withoutTheFlagAStandingAdministratorIsLeftAlone() throws Exception {
        final Path binary = ProcessUnit.binary(Files.createDirectories(dir.resolve("bin")));
        try (ProcessUnit homeserver = new ProcessUnit(env, binary, dir.resolve("unit"))) {
            homeserver.start();
            awaitPort(homeserver);
            Accounts.register(
                    overPort,
                    "porelo",
                    Accounts.password(),
                    HomeserverToken.registrationToken(env));
            prepare(null);
            homeserver.stop();
            homeserver.start();
            GateIT.awaitHomeserver(env, homeserver);

            assertThatThrownBy(() -> prepare(null))
                    .as("preparation without the flag")
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
            assertThat(homeserver.runs()).as("no run of its own").isZero();
            assertThat(GateFiles.directory(env).resolve("admin-token")).doesNotExist();
            assertThat(HomeserverConf.setting(conf, GateFiles.INNER_PORT))
                    .as("the port stays closed")
                    .isEqualTo("8009");
        }
    }

    private void adopt(final ProcessUnit homeserver) throws Failure {
        prepare(homeserver);
    }

    private void prepare(final Unit adopted) throws Failure {
        out.reset();
        GatePreparation.run(
                env,
                adopted,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private boolean prepared() throws Exception {
        return MatrixClient.JSON
                .readTree(out.toString(StandardCharsets.UTF_8))
                .path("administrator")
                .asBoolean();
    }

    private void awaitPort(final ProcessUnit homeserver) throws Failure {
        ReadinessProbe.awaitUp(
                overPort.config().homeserver(),
                env,
                homeserver,
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    /** Both sessions from before still act over the account's own port, and the room is there. */
    private void stands(
            final Accounts.Session admin, final Accounts.Session relay, final String room)
            throws Failure {
        assertThat(Accounts.whoami(overPort.as(admin.accessToken())))
                .as("the administrator's session Porelo holds")
                .isEqualTo("@porelo:kept.example");
        assertThat(Accounts.whoami(overPort.as(relay.accessToken())))
                .as("a project's session")
                .isEqualTo("@porelo-relay-demo:kept.example");
        assertThat(
                        overPort.as(admin.accessToken())
                                .get("/_matrix/client/v3/joined_rooms")
                                .path("joined_rooms")
                                .valueStream()
                                .map(JsonNode::asText))
                .as("the project's room")
                .contains(room);
    }

    private void say(final Accounts.Session account, final String room, final String words)
            throws Failure {
        overPort.as(account.accessToken())
                .put(
                        "/_matrix/client/v3/rooms/"
                                + MatrixClient.segment(room)
                                + "/send/m.room.message/"
                                + MatrixClient.segment(words),
                        MatrixClient.JSON
                                .createObjectNode()
                                .put("msgtype", "m.text")
                                .put("body", words));
    }

    private List<String> bodies(final Accounts.Session account, final String room) throws Failure {
        final List<String> bodies = new ArrayList<>();
        overPort.as(account.accessToken())
                .get(
                        "/_matrix/client/v3/rooms/"
                                + MatrixClient.segment(room)
                                + "/messages?dir=b&limit=50")
                .path("chunk")
                .forEach(event -> bodies.add(event.path("content").path("body").asText("")));
        return bodies;
    }
}
