package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The lifecycle Porelo drives for a conversation - setup, enroll, retire, join, part, clear - as
 * far as {@link ConversationIT} does not show it, against the real homeserver behind the real gate:
 * each test a homeserver account of its own.
 */
class LifecycleIT {

    private static final String PROJECT = "demo";

    private static final String CONVERSATION = "plan-a";

    private static final String SERVER = "localhost";

    private final String login = System.getProperty("user.name");

    @TempDir private Path dir;

    private GateIT.Gated gated;

    @AfterEach
    void stop() throws Exception {
        if (gated != null) {
            gated.close();
        }
    }

    /** The homeserver behind its gate, started for the tests that reach it. */
    private GateIT.Gated gated() throws Exception {
        if (gated == null) {
            final Map<String, String> env = GateIT.homeserverAccount(dir, login);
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
        return gated;
    }

    private static JsonNode done(final Transport.Result result, final String what)
            throws IOException {
        assertThat(result.exit()).as("%s: %s", what, result.err()).isEqualTo(Exit.OK);
        return result.out().isBlank()
                ? MatrixClient.JSON.createObjectNode()
                : MatrixClient.JSON.readTree(result.out());
    }

    private static Map<String, String> strings(final JsonNode node) {
        final Map<String, String> values = new HashMap<>();
        node.properties().forEach(e -> values.put(e.getKey(), e.getValue().asText()));
        return values;
    }

    /** One conversation as Porelo keeps it after {@code setup}, with what setup answered. */
    private record Talk(
            String project,
            String name,
            String room,
            Map<String, String> account,
            Map<String, String> relay,
            JsonNode answer) {

        /** The account's secrets over the relay's, as Porelo hands them back. */
        Map<String, String> held() {
            final Map<String, String> held = new HashMap<>(relay);
            held.putAll(account);
            return held;
        }
    }

    private Talk setup(final String project, final Map<String, String> held) throws Exception {
        final JsonNode made =
                done(
                        gated().verb(
                                        held,
                                        "setup",
                                        "--project",
                                        project,
                                        "--conversation",
                                        CONVERSATION),
                        "setup " + project);
        assertThat(made.path("admitted").asBoolean()).as("admitted: %s", made).isTrue();
        final Map<String, String> account = new HashMap<>(held);
        account.putAll(strings(made.path("account")));
        return new Talk(
                project,
                CONVERSATION,
                made.path("conversation").asText(),
                account,
                strings(made.path("secrets")),
                made);
    }

    private Talk setup() throws Exception {
        return setup(PROJECT, Map.of());
    }

    private Transport.Result at(final Talk talk, final String verb, final String... more)
            throws Exception {
        final List<String> args =
                new ArrayList<>(
                        List.of(verb, "--project", talk.project(), "--conversation", talk.name()));
        args.addAll(List.of(more));
        return gated().verb(talk.held(), args.toArray(String[]::new));
    }

    private JsonNode enroll(final Talk talk, final String task, final String... more)
            throws Exception {
        final List<String> args = new ArrayList<>(List.of("--task", task));
        args.addAll(List.of(more));
        return done(at(talk, "enroll", args.toArray(String[]::new)), "enroll " + task);
    }

    private String task(final String name) {
        return "@" + name + "." + login + ":" + SERVER;
    }

    private String relay(final Talk talk) {
        return "@" + new Conversation(talk.project(), talk.name()).relay(login) + ":" + SERVER;
    }

    /** What the homeserver answers a token, asked past the gate. */
    private int status(final String token) throws Exception {
        return gated().direct(token)
                .exchange(RawAsk.of("GET", "/_matrix/client/v3/account/whoami"), null)
                .status();
    }

    private String displayName(final String userId) throws Exception {
        return gated().admin()
                .get(
                        RawAsk.get(
                                "/_matrix/client/v3/profile/"
                                        + Ask.segment(userId)
                                        + "/displayname"))
                .path("displayname")
                .asText();
    }

    private String send(final Map<String, String> task, final Talk talk, final String id)
            throws IOException {
        final Path message =
                Files.writeString(dir.resolve(id + ".json"), "{\"id\":\"" + id + "\"}");
        final Path sig = Files.write(dir.resolve(id + ".json.sig"), new byte[] {1, 2, 3});
        return done(
                        Transport.run(
                                task,
                                "send",
                                message.toString(),
                                sig.toString(),
                                "--to",
                                talk.room()),
                        "send " + id)
                .path("reference")
                .asText();
    }

    /** One poll of the conversation's relay, in the state the verbs keep. */
    private Transport.Result poll(final Talk talk) throws Exception {
        final Map<String, String> relay = new HashMap<>(talk.relay());
        relay.put("XDG_STATE_HOME", gated().state().toString());
        return Transport.run(
                relay,
                "poll",
                "--into",
                Files.createTempDirectory(dir, "in").toString(),
                "--persons");
    }

    /** Harm guarded: people must distinguish the conversation's helpers from task accounts. */
    @Test
    @Timeout(300)
    @DisplayName(
            "setup names both helpers, says what it reaches, and names them again when run again")
    void setupNamesBothHelpersOnANewAndAnExistingRoom() throws Exception {
        final Talk first = setup();
        assertThat(first.relay().get(Config.HOMESERVER))
                .as("the relay reaches the gate")
                .isEqualTo(gated().url().toString());
        assertThat(first.answer().path("reaches").get(0).asText())
                .as("what the project reaches: the gate's socket")
                .isEqualTo(gated().url().getPath());
        final String adminId = "@" + Administrator.ADMIN + "." + login + ":" + SERVER;
        final String relayId = relay(first);
        assertThat(displayName(adminId))
                .as("the login's account is recognizable")
                .isEqualTo("Porelo (administrator)");
        assertThat(displayName(relayId))
                .as("the delivery account is recognizable")
                .isEqualTo("Porelo (delivery)");
        gated().direct(first.account().get(Config.ADMIN_TOKEN))
                .put(
                        RawAsk.put(
                                "/_matrix/client/v3/profile/"
                                        + Ask.segment(adminId)
                                        + "/displayname"),
                        MatrixClient.JSON
                                .createObjectNode()
                                .put("displayname", "changed administrator"));
        gated().direct(first.relay().get(Config.ACCESS_TOKEN))
                .put(
                        RawAsk.put(
                                "/_matrix/client/v3/profile/"
                                        + Ask.segment(relayId)
                                        + "/displayname"),
                        MatrixClient.JSON.createObjectNode().put("displayname", "changed relay"));

        final Talk second = setup(PROJECT, first.held());

        assertThat(second.room()).as("setup reuses the room").isEqualTo(first.room());
        assertThat(displayName(adminId))
                .as("setup restores the login's account's name")
                .isEqualTo("Porelo (administrator)");
        assertThat(displayName(relayId))
                .as("setup restores the delivery account's name")
                .isEqualTo("Porelo (delivery)");
    }

    /**
     * Harm guarded: clear leaves the relay's poll position behind, so the conversation set up again
     * ends every poll with 78, its position naming rooms the relay is no longer in.
     */
    @Test
    @Timeout(300)
    @DisplayName(
            "clear --project takes the login's relay and tasks out and forgets the relay's poll"
                    + " position; run again it removes nothing, and setup brings the relay back")
    void clearTakesTheLoginsAccountsAndThePollPositionAway() throws Exception {
        final Talk talk = setup();
        final Map<String, String> alice =
                strings(enroll(talk, "porelo-demo-alice").path("secrets"));
        send(alice, talk, "before");
        assertThat(poll(talk).exit()).as("the relay's poll before clear").isEqualTo(Exit.OK);

        final JsonNode cleared =
                done(gated().verb(talk.held(), "clear", "--project", PROJECT), "clear");

        assertThat(cleared.path("removed"))
                .extracting(JsonNode::asText)
                .containsExactlyInAnyOrder(
                        "the account " + relay(talk),
                        "the account " + task("porelo-demo-alice"),
                        "the poll position of " + relay(talk));
        assertThat(status(alice.get(Config.ACCESS_TOKEN))).as("the task's token").isEqualTo(401);
        assertThat(status(talk.account().get(Config.ADMIN_TOKEN)))
                .as("the login's own account stays")
                .isEqualTo(200);
        assertThat(
                        done(gated().verb(talk.held(), "clear", "--project", PROJECT), "again")
                                .path("removed"))
                .as("nothing left to remove")
                .isEmpty();

        final Talk anew = setup(PROJECT, talk.held());
        assertThat(anew.room()).as("the conversation's room stands").isEqualTo(talk.room());
        final Map<String, String> again =
                strings(enroll(anew, "porelo-demo-alice").path("secrets"));
        assertThat(status(again.get(Config.ACCESS_TOKEN))).isEqualTo(200);
        final Transport.Result polled = poll(anew);
        assertThat(polled.exit())
                .as("the relay's poll after setup anew: %s", polled.err())
                .isEqualTo(Exit.OK);
    }

    /** Harm guarded: clear ends a task another project works with, or puts a person out. */
    @Test
    @Timeout(300)
    void clearKeepsATaskInAnotherJoinedRoomAndNeverRetiresAPerson() throws Exception {
        final Talk talk = setup();
        final Map<String, String> task = strings(enroll(talk, "porelo-demo-alice").path("secrets"));
        final String taskToken = task.get(Config.ACCESS_TOKEN);
        final Talk other = setup("other", talk.account());
        join(other.room(), task("porelo-demo-alice"), taskToken);
        final MatrixClient nobody = gated().direct("");
        final Accounts.Session person =
                Accounts.register(
                        nobody,
                        "alice." + login,
                        // The password clear could sign in with, were it to take her for a task.
                        Accounts.password(
                                talk.account().get(Config.MACHINE_SECRET), "alice." + login),
                        HomeserverToken.registrationToken(gated().env()));
        join(talk.room(), person.userId(), person.accessToken());

        final JsonNode cleared =
                done(gated().verb(talk.held(), "clear", "--project", PROJECT), "clear");

        assertThat(cleared.path("removed"))
                .as("the relay's account goes")
                .extracting(JsonNode::asText)
                .contains("the account " + relay(talk))
                .doesNotContain("the account " + task("porelo-demo-alice"));
        assertThat(cleared.path("kept"))
                .as("the task is kept, and said why")
                .anySatisfy(
                        kept -> {
                            assertThat(kept.path("what").asText())
                                    .isEqualTo("the account " + task("porelo-demo-alice"));
                            assertThat(kept.path("why").asText()).contains("a member of");
                        });
        assertThat(status(taskToken)).as("the task's token").isEqualTo(200);
        assertThat(cleared.toString())
                .as("the person is no business of clear's")
                .doesNotContain(person.userId());
        assertThat(RoomMembers.members(gated().admin(), talk.room()))
                .as("the person stays in the room")
                .containsEntry(person.userId(), "join");
        assertThat(status(person.accessToken())).as("the person's token").isEqualTo(200);
    }

    /** The administrator invites the account into the room, and it joins. */
    private void join(final String room, final String userId, final String token) throws Exception {
        final String path = "/_matrix/client/v3/rooms/" + Ask.segment(room);
        gated().admin()
                .post(
                        RawAsk.post(path + "/invite"),
                        MatrixClient.JSON.createObjectNode().put("user_id", userId));
        gated().direct(token)
                .post(RawAsk.post(path + "/join"), MatrixClient.JSON.createObjectNode());
    }

    /**
     * Harm guarded: two projects whose names run together give two tasks one name, and the second
     * project's enroll took the first task's account over, or its retire ended it.
     */
    @Test
    @Timeout(300)
    @DisplayName(
            "enroll and retire through another project's conversation refuse a task account that is"
                    + " in a conversation's room, and change nothing")
    void anotherProjectsTaskIsLeftAlone() throws Exception {
        final Talk a = setup("a", Map.of());
        final Talk ab = setup("a-b", a.account());
        final String token =
                strings(enroll(a, "porelo-a-b-c").path("secrets")).get(Config.ACCESS_TOKEN);

        final Transport.Result enrolled = at(ab, "enroll", "--task", "porelo-a-b-c");
        final Transport.Result retired = at(ab, "retire", "--task", "porelo-a-b-c");

        assertThat(enrolled.exit()).as("enroll: %s", enrolled.err()).isEqualTo(Exit.CONFIG);
        assertThat(retired.exit()).as("retire: %s", retired.err()).isEqualTo(Exit.CONFIG);
        assertThat(status(token)).as("the first project's task keeps its token").isEqualTo(200);

        done(gated().verb(a.held(), "clear", "--project", "a"), "clear");
        final Transport.Result afterClear = at(a, "retire", "--task", "porelo-a-b-c");
        assertThat(afterClear.exit())
                .as("retire of a cleared project's task stays harmless: %s", afterClear.err())
                .isEqualTo(Exit.OK);
    }

    @Test
    @Timeout(300)
    @DisplayName(
            "The conversation's room, opened to anyone since, is refused by enroll with 78, naming"
                    + " what is wrong")
    void openedRoomIsRefused() throws Exception {
        final Talk talk = setup();
        gated().admin()
                .put(
                        RawAsk.put(
                                "/_matrix/client/v3/rooms/"
                                        + Ask.segment(talk.room())
                                        + "/state/m.room.join_rules"),
                        MatrixClient.JSON.createObjectNode().put("join_rule", "public"));

        final Transport.Result enrolled = at(talk, "enroll", "--task", "porelo-demo-alice");

        assertThat(enrolled.exit()).as(enrolled.err()).isEqualTo(Exit.CONFIG);
        assertThat(enrolled.err()).contains("its join rule is public, not invite");
    }

    @Test
    @DisplayName(
            "clear --project without the secrets of a setup says that nothing was made, and exits"
                    + " 0")
    void clearWithoutSetup() throws Exception {
        final JsonNode cleared =
                done(
                        Transport.runWithInput(Map.of(), "{}", "clear", "--project", PROJECT),
                        "clear");

        assertThat(cleared.path("removed")).isEmpty();
        assertThat(cleared.path("kept"))
                .singleElement()
                .satisfies(
                        kept ->
                                assertThat(kept.path("why").asText())
                                        .contains("no secrets from setup"));
    }

    /**
     * Harm guarded: a setup without the secret Porelo kept takes the login's account over - a new
     * password, every session of the old one ended.
     */
    @Test
    @Timeout(300)
    @DisplayName(
            "setup refuses with 78 a login whose account exists while Porelo holds no secret for it,"
                    + " and its sessions go on")
    void lostAccountIsRefused() throws Exception {
        final Talk talk = setup();

        final Transport.Result again =
                gated().verb(
                                Map.of(),
                                "setup",
                                "--project",
                                PROJECT,
                                "--conversation",
                                CONVERSATION);

        assertThat(again.exit()).as(again.err()).isEqualTo(Exit.CONFIG);
        assertThat(again.err()).contains("with another password");
        assertThat(status(talk.account().get(Config.ADMIN_TOKEN)))
                .as("the login's session")
                .isEqualTo(200);
        assertThat(status(talk.relay().get(Config.ACCESS_TOKEN)))
                .as("the relay's session")
                .isEqualTo(200);
    }

    /** Harm guarded: a login whose kept token was signed out can never be set up again. */
    @Test
    @Timeout(300)
    void aLoginWhoseKeptTokenWasSignedOutIsTakenBackBySetup() throws Exception {
        final Talk talk = setup();
        final String kept = talk.account().get(Config.ADMIN_TOKEN);
        gated().direct(kept)
                .post(
                        RawAsk.post("/_matrix/client/v3/logout"),
                        MatrixClient.JSON.createObjectNode());
        final MatrixClient.Answer refused =
                gated().direct(kept)
                        .exchange(RawAsk.of("GET", "/_matrix/client/v3/account/whoami"), null);
        assertThat(refused.status() + " " + refused.errcode())
                .as("what the homeserver says of a token it ended")
                .isEqualTo("401 M_UNKNOWN_TOKEN");

        final Talk again = setup(PROJECT, talk.held());

        assertThat(status(again.account().get(Config.ADMIN_TOKEN)))
                .as("the login's new session")
                .isEqualTo(200);
    }

    @Test
    @Timeout(300)
    @DisplayName("A login token the homeserver refuses is said as not valid, with 78")
    void wrongTokenIsSaidAsNotValid() throws Exception {
        final Talk talk = setup();
        final Map<String, String> wrong = new HashMap<>(talk.held());
        wrong.put(Config.ADMIN_TOKEN, "not-a-token");

        final Transport.Result result =
                gated().verb(
                                wrong,
                                "enroll",
                                "--project",
                                PROJECT,
                                "--conversation",
                                CONVERSATION,
                                "--task",
                                "porelo-demo-alice");

        assertThat(result.exit()).as(result.err()).isEqualTo(Exit.CONFIG);
        assertThat(result.err()).contains("is not valid");
    }

    /**
     * A verb as a Porelo that hands its secrets on the input runs it: one object on stdin, and an
     * environment with a stale token of the old way in it that must not be read.
     */
    private JsonNode onInput(final JsonNode secrets, final boolean settings, final String... args)
            throws Exception {
        final ObjectNode input = MatrixClient.JSON.createObjectNode();
        if (settings) {
            input.set("settings", MatrixClient.JSON.readTree(gated().settings()));
        }
        input.set("secrets", secrets);
        final Map<String, String> env = new HashMap<>();
        env.put("XDG_STATE_HOME", gated().state().toString());
        env.put(Config.ACCESS_TOKEN, "syt_stale_token_of_the_old_way");
        env.put(Config.ADMIN_TOKEN, "syt_stale_token_of_the_old_way");
        return done(
                Transport.runWithInput(env, MatrixClient.JSON.writeValueAsString(input), args),
                String.join(" ", args));
    }

    /** Both kept maps as one, as Porelo hands them on the input. */
    private static ObjectNode merged(final JsonNode... maps) {
        final ObjectNode merged = MatrixClient.JSON.createObjectNode();
        for (final JsonNode map : maps) {
            map.properties().forEach(entry -> merged.set(entry.getKey(), entry.getValue()));
        }
        return merged;
    }

    /** Harm guarded: a token only found where another process of the account reads it. */
    @Test
    @Timeout(300)
    @DisplayName(
            "With every secret on the input and a stale token in the environment, tasks are"
                    + " enrolled and talk: send, poll by the relay, receipt")
    void tasksTalkWithTheirSecretsOnTheInput() throws Exception {
        final String[] conversation = {"--project", PROJECT, "--conversation", CONVERSATION};
        final JsonNode setup =
                onInput(
                        MatrixClient.JSON.createObjectNode(),
                        true,
                        "setup",
                        conversation[0],
                        conversation[1],
                        conversation[2],
                        conversation[3],
                        "--login",
                        login);
        final ObjectNode lifecycle = merged(setup.path("account"), setup.path("secrets"));
        final JsonNode alice =
                onInput(
                                lifecycle,
                                true,
                                "enroll",
                                conversation[0],
                                conversation[1],
                                conversation[2],
                                conversation[3],
                                "--task",
                                "porelo-demo-alice")
                        .path("secrets");
        onInput(
                lifecycle,
                true,
                "enroll",
                conversation[0],
                conversation[1],
                conversation[2],
                conversation[3],
                "--task",
                "porelo-demo-bob");

        final Path message =
                Files.writeString(
                        dir.resolve("m.json"), "{\"to\":\"bob\"}", StandardCharsets.UTF_8);
        final Path sig = Files.write(dir.resolve("m.json.sig"), new byte[] {1, 2, 3});
        final String reference =
                onInput(
                                alice,
                                false,
                                "send",
                                message.toString(),
                                sig.toString(),
                                "--to",
                                setup.path("conversation").asText())
                        .path("reference")
                        .asText();
        final Path inbound = Files.createDirectories(dir.resolve("in"));
        onInput(setup.path("secrets"), false, "poll", "--into", inbound.toString());
        try (Stream<Path> files = Files.list(inbound)) {
            assertThat(files.map(f -> f.getFileName().toString()))
                    .as("the relay polled with its token from the input")
                    .anyMatch(name -> name.endsWith(".json"));
        }
        assertThat(
                        onInput(alice, false, "receipt", reference, "--by", task("porelo-demo-bob"))
                                .path("state")
                                .asText())
                .isEqualTo("delivered");
    }

    @Test
    @Timeout(300)
    @DisplayName("Enrolling a task again - its token lost - gives the same account a new token")
    void enrollAgain() throws Exception {
        final Talk talk = setup();
        final String first =
                enroll(talk, "porelo-demo-alice")
                        .path("secrets")
                        .path(Config.ACCESS_TOKEN)
                        .asText();

        final JsonNode again = enroll(talk, "porelo-demo-alice");

        final String second = again.path("secrets").path(Config.ACCESS_TOKEN).asText();
        assertThat(again.path("address").asText()).isEqualTo(task("porelo-demo-alice"));
        assertThat(second).isNotEqualTo(first);
        assertThat(status(second)).isEqualTo(200);
    }

    @Test
    @Timeout(300)
    @DisplayName(
            "A task is shown by the nickname enroll --display gives it, by its name without one,"
                    + " and renamed by enrolling again")
    void nickname() throws Exception {
        final Talk talk = setup();
        final String plain = enroll(talk, "porelo-demo-alice").path("address").asText();
        assertThat(displayName(plain)).isEqualTo("porelo-demo-alice");

        final String named =
                enroll(talk, "porelo-demo-alice", "--display", " Schreiberin Ä ")
                        .path("address")
                        .asText();
        assertThat(named).as("the id stays, so every address Porelo keeps does").isEqualTo(plain);
        assertThat(displayName(named)).isEqualTo("Schreiberin Ä");

        for (final String wrong :
                new String[] {"", "  ", "a@b", "a:b", "x".repeat(65), "line\nbreak"}) {
            assertThat(at(talk, "enroll", "--task", "porelo-demo-alice", "--display", wrong).exit())
                    .as("'%s'", wrong)
                    .isEqualTo(Exit.USAGE);
        }
        assertThat(at(talk, "setup", "--display", "x").exit()).isEqualTo(Exit.USAGE);
    }

    @Test
    @Timeout(300)
    @DisplayName("rename, with the task's own token, changes the name it shows and keeps its token")
    void rename() throws Exception {
        final Talk talk = setup();
        final JsonNode alice = enroll(talk, "porelo-demo-alice", "--display", "Ada");
        final Map<String, String> task = strings(alice.path("secrets"));

        done(Transport.run(task, "rename", "--display", "Grace"), "rename");

        assertThat(displayName(alice.path("address").asText())).isEqualTo("Grace");
        assertThat(status(task.get(Config.ACCESS_TOKEN))).isEqualTo(200);
        assertThat(Transport.run(task, "rename", "--display", "a@b").exit()).isEqualTo(Exit.USAGE);
        assertThat(Transport.run(task, "rename").exit()).isEqualTo(Exit.USAGE);
    }

    @Test
    @Timeout(300)
    @DisplayName("A retired task's token is refused from then on; retiring it again is harmless")
    void retire() throws Exception {
        final Talk talk = setup();
        final String token =
                enroll(talk, "porelo-demo-alice")
                        .path("secrets")
                        .path(Config.ACCESS_TOKEN)
                        .asText();

        done(at(talk, "retire", "--task", "porelo-demo-alice"), "retire");
        done(at(talk, "retire", "--task", "porelo-demo-alice"), "retire again");

        assertThat(status(token)).isEqualTo(401);
    }

    /**
     * Harm guarded: the homeserver's limit on sign-ins refuses one in the middle of a stop or a
     * start, and Porelo is left with a token the homeserver has ended.
     */
    @ParameterizedTest
    @CsvSource({"0,true", "1,false", "2,true"})
    @Timeout(300)
    @DisplayName(
            "A task stopped and started until the homeserver refuses a sign-in is wholly as before"
                    + " or wholly taken out")
    void aRefusedSignInLeavesNoEndedToken(final int signedInBefore, final boolean handed)
            throws Exception {
        final Talk talk = setup();
        final String task = "porelo-demo-alice";
        final String id = task(task);
        String token = enroll(talk, task).path("secrets").path(Config.ACCESS_TOKEN).asText();
        // Sessions of other devices, which a start ends too; and so the limit meets each of the
        // sign-ins a stop or a start might need.
        final List<String> others = new ArrayList<>();
        for (int i = 0; i < signedInBefore; i++) {
            final String localpart = task + "." + login;
            others.add(
                    Accounts.login(
                                    gated().direct(""),
                                    localpart,
                                    Accounts.password(
                                            talk.account().get(Config.MACHINE_SECRET), localpart))
                            .accessToken());
        }
        for (final String other : others) {
            assertThat(status(other)).as("another device's token").isEqualTo(200);
        }
        for (int round = 1; round <= 30; round++) {
            final Transport.Result enrolled = at(talk, "enroll", "--task", task);
            System.out.printf("round %d enroll %d %s%n", round, enrolled.exit(), enrolled.err());
            if (enrolled.exit() != Exit.OK) {
                assertThat(enrolled.err()).contains("M_LIMIT_EXCEEDED");
                assertThat(status(token))
                        .as("the token before a refused start")
                        .isEqualTo(round == 1 ? 200 : 401);
                return;
            }
            assertThat(status(token)).as("the token before a start").isEqualTo(401);
            for (final String other : others) {
                assertThat(status(other)).as("another device's token").isEqualTo(401);
            }
            token =
                    MatrixClient.JSON
                            .readTree(enrolled.out())
                            .path("secrets")
                            .path(Config.ACCESS_TOKEN)
                            .asText();
            // Porelo hands over the task's token; without it the verb has to sign in.
            final Map<String, String> held = talk.held();
            if (handed) {
                held.put(Config.ACCESS_TOKEN, token);
            }
            final Transport.Result retired =
                    gated().verb(
                                    held,
                                    "retire",
                                    "--project",
                                    talk.project(),
                                    "--conversation",
                                    talk.name(),
                                    "--task",
                                    task);
            final int status = status(token);
            final String membership =
                    RoomMembers.membership(
                            gated().direct(talk.account().get(Config.ADMIN_TOKEN)),
                            talk.room(),
                            id);
            System.out.printf(
                    "round %d retire %d, token %d, %s %s%n",
                    round, retired.exit(), status, membership, retired.err());
            if (retired.exit() != Exit.OK) {
                assertThat(handed).as("a retire handed the token signs in nowhere").isFalse();
                assertThat(retired.err()).contains("M_LIMIT_EXCEEDED");
                assertThat(status).as("the token of a task still in the room").isEqualTo(200);
                assertThat(membership).isEqualTo("join");
                return;
            }
            assertThat(status).as("the token of a task taken out").isEqualTo(401);
            assertThat(membership).isEqualTo("leave");
        }
        throw new AssertionError("the homeserver refused no sign-in in 30 rounds");
    }

    /**
     * Harm guarded: clear calls a login gone whose own token alone has ended, and leaves its task's
     * and its relay's tokens valid for good.
     */
    @Test
    @Timeout(300)
    @DisplayName(
            "clear takes a login's accounts out of its conversations though the login's own token"
                    + " has ended")
    void clearWithAnEndedTokenOfTheLogin() throws Exception {
        final Talk talk = setup();
        final String token =
                enroll(talk, "porelo-demo-alice")
                        .path("secrets")
                        .path(Config.ACCESS_TOKEN)
                        .asText();
        final String relay = talk.relay().get(Config.ACCESS_TOKEN);
        final String own = talk.account().get(Config.ADMIN_TOKEN);
        gated().direct(own).post(Ask.of(MatrixRoutes.LOGOUT), MatrixClient.JSON.createObjectNode());
        assertThat(status(own)).as("the login's own token").isEqualTo(401);
        assertThat(List.of(status(token), status(relay)))
                .as("the task's and the relay's token before")
                .containsExactly(200, 200);

        done(gated().verb(talk.held(), "clear", "--project", PROJECT), "clear");

        assertThat(List.of(status(token), status(relay)))
                .as("the task's and the relay's token after clear ended with 0")
                .containsExactly(401, 401);
        done(gated().verb(talk.held(), "clear", "--project", PROJECT), "clear again");
    }

    /**
     * Harm guarded: clear calls a login gone that the gate only refuses for now, and its task's and
     * its relay's tokens go on working.
     */
    @Test
    @Timeout(300)
    @DisplayName(
            "clear fails for a login the gate refuses while its tokens work, and calls it gone once"
                    + " it is expelled and they are refused")
    void clearOfALoginTheGateRefuses() throws Exception {
        final Talk talk = setup();
        final String token =
                enroll(talk, "porelo-demo-alice")
                        .path("secrets")
                        .path(Config.ACCESS_TOKEN)
                        .asText();
        final String relay = talk.relay().get(Config.ACCESS_TOKEN);
        final Path group = Path.of(gated().env().get("PORELO_MATRIX_GATE_GROUP_FILE"));
        final String admitted = Files.readString(group);

        Files.writeString(group, "porelo-people:x:101:\n");
        final Transport.Result refused = gated().verb(talk.held(), "clear", "--project", PROJECT);

        assertThat(List.of(status(token), status(relay))).containsExactly(200, 200);
        assertThat(refused.exit()).as("clear: %s", refused.err()).isEqualTo(Exit.CONFIG);
        assertThat(refused.err()).contains("its tasks and relays are left");

        Files.writeString(group, admitted);
        final ObjectNode input = MatrixClient.JSON.createObjectNode();
        input.putObject("secrets")
                .put(
                        Config.ADMIN_TOKEN,
                        GateFiles.readToken(
                                GateFiles.directory(gated().env()).resolve("admin-token")));
        done(Transport.runWithInput(gated().env(), input.toString(), "expel", login), "expel");

        assertThat(List.of(status(token), status(relay)))
                .as("the task's and the relay's token of an expelled login")
                .containsExactly(401, 401);
        assertThat(
                        done(gated().verb(talk.held(), "clear", "--project", PROJECT), "clear")
                                .path("kept")
                                .toString())
                .contains("had let this login go already");
    }

    /** Harm guarded: retries and absent memberships must not change an unrelated account. */
    @Test
    @Timeout(300)
    @DisplayName("part twice or without membership succeeds with nothing to do")
    void partAgainOrWithoutMembershipDoesNothing() throws Exception {
        final Talk talk = setup();
        done(at(talk, "join", "--person", "carol"), "join");
        final MatrixClient nobody = gated().direct("");
        final Accounts.Session unused =
                Accounts.register(
                        nobody,
                        "dave",
                        Accounts.password(),
                        HomeserverToken.registrationToken(gated().env()));
        assertThat(status(unused.accessToken()))
                .as("the account with no room starts valid")
                .isEqualTo(200);

        assertThat(done(at(talk, "part", "--person", "carol"), "part"))
                .as("the first part actually removes a member")
                .isEqualTo(MatrixClient.JSON.createObjectNode().put("removed", "@carol:" + SERVER));
        for (final String person : new String[] {"carol", "dave", "unknown"}) {
            assertThat(done(at(talk, "part", "--person", person), "part " + person))
                    .as("part of %s has nothing to do", person)
                    .isEqualTo(MatrixClient.JSON.createObjectNode());
        }
        assertThat(status(unused.accessToken()))
                .as("an account that never joined keeps its session")
                .isEqualTo(200);
        assertThat(Accounts.available(nobody, "unknown"))
                .as("part never creates an unknown account")
                .isTrue();
    }

    @Test
    @DisplayName(
            "Arguments not in the lifecycle's shape are 64, and a person named like the machinery"
                    + " is refused with 78 before anything is reached")
    void badArguments() throws Exception {
        // A socket nobody listens on: nothing these verbs do may reach a homeserver.
        final String settings =
                "{\"homeserver\":\"unix:" + dir.resolve("none.sock").toUri().getRawPath() + "\"}";
        final Map<String, String> env = Map.of("XDG_STATE_HOME", dir.resolve("state").toString());
        assertThat(
                        Transport.runWithInput(
                                        env,
                                        settings,
                                        "setup",
                                        "--project",
                                        PROJECT,
                                        "--login",
                                        login)
                                .exit())
                .as("setup without --conversation")
                .isEqualTo(Exit.USAGE);
        assertThat(
                        Transport.runWithInput(
                                        env,
                                        settings,
                                        "enroll",
                                        "--project",
                                        PROJECT,
                                        "--conversation",
                                        CONVERSATION)
                                .exit())
                .as("enroll without --task")
                .isEqualTo(Exit.USAGE);
        assertThat(
                        Transport.runWithInput(
                                        env,
                                        settings,
                                        "setup",
                                        "--project",
                                        "Has Spaces",
                                        "--conversation",
                                        CONVERSATION)
                                .exit())
                .as("a project no name")
                .isEqualTo(Exit.USAGE);
        assertThat(
                        Transport.runWithInput(
                                        env,
                                        settings,
                                        "join",
                                        "--project",
                                        PROJECT,
                                        "--conversation",
                                        CONVERSATION,
                                        "--person",
                                        "porelo-admin",
                                        "--login",
                                        login)
                                .exit())
                .as("a person named like the machinery")
                .isEqualTo(Exit.CONFIG);
    }
}
