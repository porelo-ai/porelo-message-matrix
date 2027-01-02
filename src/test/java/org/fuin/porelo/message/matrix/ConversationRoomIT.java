package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A conversation's room as the homeserver account keeps it: held by its holder, never one somebody
 * else made, and closed to whoever is taken out; against the real homeserver behind its gate.
 */
class ConversationRoomIT {

    private static final String SERVER = "localhost";

    private final String login = System.getProperty("user.name");

    @TempDir private Path dir;

    private GateIT.Gated gated;

    /** The homeserver behind its gate, its holder writing its record beside the feature's lock. */
    @BeforeEach
    void start() throws Exception {
        final Map<String, String> env = GateIT.homeserverAccount(dir, login);
        Files.createDirectory(dir.resolve("matrix.d"));
        GateIT.prepareGateMode(env);
        gated =
                GateIT.Gated.start(
                        env,
                        new ProcessUnit(
                                env,
                                ProcessUnit.binary(Files.createDirectories(dir.resolve("bin"))),
                                dir.resolve("unit")),
                        dir.resolve("client.sock"),
                        dir.resolve("porelo"));
    }

    @AfterEach
    void stop() throws Exception {
        if (gated != null) {
            gated.close();
        }
    }

    /** A removal's {@code flock -x -n} on the feature's lock, running a harmless command. */
    private int removalTry() throws Exception {
        final Process p =
                new ProcessBuilder(
                                "flock",
                                "-x",
                                "-n",
                                dir.resolve("matrix.lock").toString(),
                                "echo",
                                "marker")
                        .redirectErrorStream(true)
                        .start();
        p.getInputStream().readAllBytes();
        assertThat(p.waitFor(30, TimeUnit.SECONDS)).as("flock ends").isTrue();
        return p.exitValue();
    }

    private String record() throws Exception {
        try (var files = Files.list(dir.resolve("matrix.d"))) {
            final List<Path> records =
                    files.filter(f -> !f.getFileName().toString().startsWith(".")).toList();
            assertThat(records).as("one holder's record").hasSize(1);
            return Files.readString(records.getFirst());
        }
    }

    private String id(final String localpart) {
        return "@" + localpart + ":" + SERVER;
    }

    private static String path(final String room) {
        return "/_matrix/client/v3/rooms/" + Ask.segment(room);
    }

    @Test
    @Timeout(300)
    @DisplayName(
            "The holder holds matrix while the homeserver keeps a conversation room, saying so in"
                    + " general words")
    void theHomeserverIsHeldWhileItKeepsAConversationRoom() throws Exception {
        // The holder holds from its start until its first count, and answers only after that one.
        assertThat(MatrixFeature.ask(gated.env(), "recount").path("rooms").asInt(-1))
                .as("the rooms the holder counts")
                .isZero();
        assertThat(removalTry()).as("no room yet, nothing held").isZero();

        gated.setup(Map.of(), "alpha", "plan-a");

        assertThat(removalTry()).as("a removal is refused while the room stands").isEqualTo(1);
        assertThat(record())
                .contains("\"holder\":\"porelo-message-transport-matrix\"")
                .contains("\"why\":\"keeps ")
                .doesNotContain("alpha")
                .doesNotContain("plan-a");
    }

    /**
     * Harm guarded: a room somebody else made under a conversation's alias is taken and its members
     * changed, or a login's provisioning account makes a room under such an alias through the gate.
     */
    @Test
    @Timeout(300)
    void aRoomTheAdministratorDidNotMakeIsLeftAlone() throws Exception {
        final MatrixClient nobody = gated.direct("");
        final Accounts.Session bob =
                Accounts.register(
                        nobody,
                        "bob",
                        Accounts.secret(),
                        HomeserverToken.registrationToken(gated.env()));
        final MatrixClient asBob = nobody.as(bob.accessToken());
        final ObjectNode create =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("preset", "private_chat")
                        .put("room_alias_name", new Conversation("foreign", "c").aliasLocalpart());
        final String foreign =
                asBob.post(RawAsk.post("/_matrix/client/v3/createRoom"), create)
                        .path("room_id")
                        .asText();

        final JsonNode first = gated.setup(Map.of(), "foreign", "c");
        assertThat(first.path("admitted").asBoolean())
                .as("the conversation is not taken: %s", first)
                .isFalse();
        final Map<String, String> account = GateIT.Gated.strings(first.path("account"));
        assertThat(account.get(Config.MACHINE_SECRET)).as("the secret just made").isNotBlank();
        for (final String run : List.of("second", "third")) {
            final Transport.Result again =
                    gated.verb(account, "setup", "--project", "foreign", "--conversation", "c");
            assertThat(again.exit())
                    .as("the %s setup: %s", run, again.err())
                    .isEqualTo(Exit.CONFIG);
            assertThat(again.err())
                    .as("why the %s setup ends", run)
                    .contains(bob.userId())
                    .contains("not the room Porelo made");
        }
        assertThat(first.path("refused").asText())
                .as("why the first setup is not admitted")
                .contains(bob.userId())
                .contains("not the room Porelo made");
        final Transport.Result enroll =
                gated.verb(
                        account,
                        "enroll",
                        "--project",
                        "foreign",
                        "--conversation",
                        "c",
                        "--task",
                        "porelo-foreign-worker");
        assertThat(enroll.exit()).as("enroll: %s", enroll.err()).isNotZero();
        final JsonNode joined =
                asBob.get(RawAsk.get(path(foreign) + "/joined_members")).path("joined");
        assertThat(joined.size()).as("the foreign room is as it was").isEqualTo(1);
        assertThat(joined.has(bob.userId())).as("with its maker alone").isTrue();
        assertThat(RoomMembers.members(asBob, foreign))
                .as("nobody of Porelo's invited")
                .containsOnlyKeys(bob.userId());

        gated.setup(account, "client", "c");
        assertThat(
                        gated.through(account.get(Config.ADMIN_TOKEN))
                                .exchange(
                                        RawAsk.of("POST", "/_matrix/client/v3/createRoom"),
                                        MatrixClient.JSON
                                                .createObjectNode()
                                                .put(
                                                        "room_alias_name",
                                                        new Conversation("client", "d")
                                                                .aliasLocalpart()))
                                .status())
                .as("a login's provisioning account makes no conversation's room through the gate")
                .isEqualTo(403);
    }

    /** Harm guarded: the secret a first setup made is lost, and with it the login's account. */
    @Test
    @Timeout(300)
    void aFirstSetupTheGateRefusesNamesTheNewSecretAndTheRepeatEnds78() throws Exception {
        final ObjectNode create =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("preset", "private_chat")
                        .put("room_alias_name", new Conversation("shut", "c").aliasLocalpart());
        create.putArray("initial_state")
                .addObject()
                .put("type", "m.room.guest_access")
                .put("state_key", "")
                .putObject("content")
                .put("guest_access", "forbidden");
        gated.admin().post(RawAsk.post("/_matrix/client/v3/createRoom"), create);

        final JsonNode first = gated.setup(Map.of(), "shut", "c");

        assertThat(first.path("admitted").asBoolean(true)).as("admitted: %s", first).isFalse();
        assertThat(first.has("refused")).as("only a foreign room is named: %s", first).isFalse();
        final Map<String, String> account = GateIT.Gated.strings(first.path("account"));
        assertThat(account.get(Config.MACHINE_SECRET)).as("the secret just made").isNotBlank();
        final Transport.Result again =
                gated.verb(account, "setup", "--project", "shut", "--conversation", "c");
        assertThat(again.exit()).as("setup again: %s", again.err()).isEqualTo(Exit.CONFIG);
        assertThat(again.err())
                .as("why the repeat ends")
                .contains("the gate does not let this login open");
        assertThat(
                        gated.direct(account.get(Config.ADMIN_TOKEN))
                                .exchange(
                                        RawAsk.of("GET", "/_matrix/client/v3/account/whoami"), null)
                                .status())
                .as("the login's token still answers")
                .isEqualTo(200);
    }

    /** What this client's account reads of the room, or what stopped it. */
    private static String readBy(final MatrixClient client, final String room) {
        try {
            return client.get(RawAsk.get(path(room) + "/messages?dir=b&limit=50")).toString();
        } catch (final Failure refused) {
            return "refused: " + refused.getMessage();
        }
    }

    private void sayAsTheAdministrator(final String room, final String text) throws Exception {
        gated.admin()
                .put(
                        RawAsk.put(path(room) + "/send/m.room.message/" + text),
                        MatrixClient.JSON
                                .createObjectNode()
                                .put("msgtype", "m.text")
                                .put("body", text));
    }

    /** Harm guarded: a login taken out of a conversation goes on reading what is said in it. */
    @Test
    @Timeout(300)
    void aMemberTakenOutReadsNothingSaidAfter() throws Exception {
        final JsonNode made = gated.setup(Map.of(), "demo", "plan-a");
        final Map<String, String> held = GateIT.Gated.strings(made.path("account"));
        held.putAll(GateIT.Gated.strings(made.path("secrets")));
        final String room = made.path("conversation").asText();
        GateIT.Gated.done(
                gated.verb(
                        held,
                        "join",
                        "--project",
                        "demo",
                        "--conversation",
                        "plan-a",
                        "--person",
                        "bob"),
                "join");
        final MatrixClient nobody = gated.direct("");
        final MatrixClient bob =
                nobody.as(
                        Accounts.register(
                                        nobody,
                                        "bob",
                                        Accounts.secret(),
                                        HomeserverToken.registrationToken(gated.env()))
                                .accessToken());
        bob.post(
                RawAsk.post("/_matrix/client/v3/join/" + Ask.segment(room)),
                MatrixClient.JSON.createObjectNode());
        sayAsTheAdministrator(room, "said-while-in");
        assertThat(readBy(bob, room)).as("a member reads").contains("said-while-in");

        final JsonNode out =
                GateIT.Gated.done(
                        gated.verb(
                                held,
                                "part",
                                "--project",
                                "demo",
                                "--conversation",
                                "plan-a",
                                "--person",
                                "bob"),
                        "part");
        assertThat(out.path("removed").asText())
                .as("the answer names who went")
                .isEqualTo(id("bob"));
        sayAsTheAdministrator(room, "said-after-out");
        assertThat(readBy(bob, room)).as("what it reads now").doesNotContain("said-after-out");
    }
}
