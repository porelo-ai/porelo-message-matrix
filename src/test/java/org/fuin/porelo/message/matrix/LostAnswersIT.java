package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Writes the real homeserver carried out and whose answer was lost: nothing is made twice, and a
 * verb that ended on it finishes when it is run again.
 */
class LostAnswersIT {

    /** Waits a tenth as long between two tries, so a server that is gone is met in a second. */
    private static final List<String> LIMITS =
            List.of("--limits", "services=0.1,machines=1.0,polling=1.0,retries=1.0");

    private final String login = System.getProperty("user.name");

    @TempDir private Path dir;

    /** A verb of the login's Porelo that reaches the gate through {@code url}. */
    private Transport.Result verb(
            final Path socket, final Map<String, String> held, final String... args) {
        final Map<String, String> env = new HashMap<>(held);
        env.put("XDG_STATE_HOME", dir.resolve("porelo").toString());
        final List<String> all = new ArrayList<>(LIMITS);
        all.addAll(List.of(args));
        all.addAll(List.of("--login", login));
        return Transport.runWithInput(
                env, "{\"homeserver\":\"unix:" + socket + "\"}", all.toArray(String[]::new));
    }

    private ProcessUnit unit(final Map<String, String> env) throws Exception {
        return new ProcessUnit(
                env,
                ProcessUnit.binary(Files.createDirectories(dir.resolve("bin"))),
                dir.resolve("unit"));
    }

    /** The homeserver's own socket behind one that loses answers. */
    private static LosingSocket before(final Map<String, String> env) throws Exception {
        final Path socket = GateFiles.socket(env);
        final Path real = Files.move(socket, socket.resolveSibling("real.sock"));
        return new LosingSocket(socket, real);
    }

    private static JsonNode done(final Transport.Result result, final String what)
            throws Exception {
        assertThat(result.exit()).as("%s: %s", what, result.err()).isZero();
        return MatrixClient.JSON.readTree(result.out());
    }

    private static int status(final GateIT.Gated gated, final String token) throws Exception {
        return gated.direct(token).exchange(Ask.of(MatrixRoutes.WHOAMI), null).status();
    }

    /** Harm guarded: the administrator's only password is gone, and the gate serves nobody. */
    @Test
    @Timeout(180)
    void preparationTakesTheAdministratorWhoseRegistrationWasNotAnswered() throws Exception {
        final Map<String, String> env = GateIT.homeserverAccount(dir, login);
        GateIT.prepareGateMode(env);
        try (ProcessUnit homeserver = unit(env)) {
            homeserver.start();
            GateIT.awaitHomeserver(env, homeserver);
            try (LosingSocket socket = before(env)) {
                final int[] registrations = {0};
                socket.lose(request -> request.endsWith("/register") && ++registrations[0] == 2);

                final Transport.Result prepared = Transport.run(env, "gate", "--prepare");

                assertThat(done(prepared, "gate --prepare").path("administrator").asBoolean())
                        .as("the administrator: %s", prepared.err())
                        .isTrue();
                assertThat(prepared.err()).contains("/register failed", "it had taken effect");
                assertThat(socket.requests())
                        .as("the challenge and one registration")
                        .filteredOn(request -> request.endsWith("/register"))
                        .hasSize(2);
                assertThat(
                                done(Transport.run(env, "gate", "--prepare"), "again")
                                        .path("administrator")
                                        .asBoolean())
                        .as("the token kept is the administrator's")
                        .isTrue();
            }
        }
    }

    /** Harm guarded: a message, a room or an account made twice, or a session nobody can end. */
    @Test
    @Timeout(1200)
    void whatEndedOnALostAnswerFinishesOnItsSecondRunAndMakesNothingTwice() throws Exception {
        final Map<String, String> env = GateIT.homeserverAccount(dir, login);
        GateIT.prepareGateMode(env);
        final Path gateSocket = dir.resolve("client.sock");
        final Path toGate = dir.resolve("lossy.sock");
        try (GateIT.Gated gated =
                        GateIT.Gated.start(env, unit(env), gateSocket, dir.resolve("porelo"));
                LosingSocket gate = new LosingSocket(toGate, gateSocket);
                LosingSocket homeserver = before(env)) {
            Map<String, String> held = Map.of();
            int rooms = 0;
            boolean setupStopped = true;
            boolean clearStopped = true;
            // The second write first: it registers the login's own account, once for all projects.
            for (int write = 2; setupStopped || clearStopped; write++) {
                final String project = "lost" + write;
                final String[] setup = {"setup", "--project", project, "--conversation", "c"};
                gate.goneAtWrite(write);
                final Transport.Result cut = verb(toGate, held, setup);
                setupStopped = gate.back();
                final Map<String, String> kept = new HashMap<>(held);
                if (cut.exit() == Exit.OK) {
                    kept.putAll(
                            GateIT.Gated.strings(
                                    MatrixClient.JSON.readTree(cut.out()).path("account")));
                } else {
                    assertThat(cut.exit())
                            .as("setup cut at write %s: %s", write, cut.err())
                            .isEqualTo(Exit.TEMPORARY);
                }

                final JsonNode made =
                        done(verb(toGate, kept, setup), "setup again after write " + write);
                assertThat(made.path("admitted").asBoolean()).as("admitted: %s", made).isTrue();
                rooms++;
                assertThat(
                                gated.admin()
                                        .get(Ask.of(MatrixRoutes.JOINED_ROOMS))
                                        .path("joined_rooms"))
                        .as("rooms after setup was cut at write %s", write)
                        .filteredOn(room -> isAConversation(gated, room.asText()))
                        .hasSize(rooms);
                kept.putAll(GateIT.Gated.strings(made.path("account")));
                held = Map.copyOf(kept);
                final Map<String, String> all =
                        new HashMap<>(GateIT.Gated.strings(made.path("secrets")));
                final String relay = all.get(Config.ACCESS_TOKEN);
                all.putAll(held);
                final String task =
                        done(
                                        verb(
                                                toGate,
                                                all,
                                                "enroll",
                                                "--project",
                                                project,
                                                "--conversation",
                                                "c",
                                                "--task",
                                                "porelo-" + project + "-a"),
                                        "enroll")
                                .path("secrets")
                                .path(Config.ACCESS_TOKEN)
                                .asText();
                assertThat(status(gated, task)).as("the task's token").isEqualTo(200);

                gate.goneAtWrite(write - 1);
                final Transport.Result halfCleared =
                        verb(toGate, all, "clear", "--project", project);
                clearStopped = gate.back();
                assertThat(halfCleared.exit())
                        .as("clear cut at write %s: %s", write - 1, halfCleared.err())
                        .isEqualTo(clearStopped ? Exit.TEMPORARY : Exit.OK);
                done(verb(toGate, all, "clear", "--project", project), "clear again");
                assertThat(status(gated, task))
                        .as("the task's token after clear was cut at write %s", write - 1)
                        .isEqualTo(401);
                assertThat(status(gated, relay))
                        .as("the relay's token after clear was cut at write %s", write - 1)
                        .isEqualTo(401);
            }

            aRoomWhoseMakingWasNotAnsweredIsTaken(toGate, homeserver, held);
            aMessageWhoseSendWasNotAnsweredStandsOnce(gated, toGate, gate, held);
        }
    }

    private static boolean isAConversation(final GateIT.Gated gated, final String room) {
        try {
            final JsonNode alias =
                    gated.admin().find(Ask.of(MatrixRoutes.STATE, room, "m.room.canonical_alias"));
            return alias != null && alias.path("alias").asText("").startsWith("#porelo-");
        } catch (final Exception ex) {
            throw new AssertionError(ex);
        }
    }

    private void aRoomWhoseMakingWasNotAnsweredIsTaken(
            final Path toGate, final LosingSocket homeserver, final Map<String, String> held)
            throws Exception {
        homeserver.requests();
        homeserver.lose(request -> request.endsWith("/createRoom"));
        final JsonNode made =
                done(
                        verb(toGate, held, "setup", "--project", "room", "--conversation", "c"),
                        "setup whose createRoom was not answered");
        assertThat(made.path("admitted").asBoolean()).as("admitted: %s", made).isTrue();
        assertThat(homeserver.requests())
                .filteredOn(request -> request.endsWith("/createRoom"))
                .hasSize(1);
    }

    private void aMessageWhoseSendWasNotAnsweredStandsOnce(
            final GateIT.Gated gated,
            final Path toGate,
            final LosingSocket gate,
            final Map<String, String> held)
            throws Exception {
        final JsonNode talk =
                done(
                        verb(toGate, held, "setup", "--project", "room", "--conversation", "c"),
                        "setup");
        final String room = talk.path("conversation").asText();
        final Path message = Files.writeString(dir.resolve("m"), "once", StandardCharsets.UTF_8);
        final Path signature = Files.write(dir.resolve("m.sig"), new byte[256]);
        gate.requests();
        gate.lose(request -> request.contains("/send/"));

        final Transport.Result sent =
                Transport.run(
                        GateIT.Gated.strings(talk.path("secrets")),
                        "send",
                        message.toString(),
                        signature.toString(),
                        "--to",
                        room);

        assertThat(sent.exit()).as("send: %s", sent.err()).isZero();
        assertThat(gate.requests())
                .as("the send arrived twice")
                .filteredOn(request -> request.contains("/send/"))
                .hasSize(2);
        assertThat(
                        gated.admin()
                                .get(
                                        Ask.of(MatrixRoutes.MESSAGES, room)
                                                .with("dir", "b")
                                                .with("limit", "50"))
                                .path("chunk"))
                .filteredOn(event -> event.path("content").has(SendService.MESSAGE_FIELD))
                .as("the message in the room")
                .hasSize(1);
    }
}
