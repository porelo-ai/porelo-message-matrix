package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A plan's conversation on the real homeserver behind the real gate. The caller is this test's own
 * login, as the kernel names it; another login acts on the gate's side of the socket.
 */
class ConversationIT {

    private static final String PROJECT = "demo";

    private static final String WORKER = "porelo-demo-worker";

    private static final String READER = "porelo-demo-reader";

    private final String login = System.getProperty("user.name");

    @TempDir private Path dir;

    private final Map<String, String> env = new HashMap<>();

    private ProcessUnit homeserver;

    private Process gate;

    private Process holder;

    private Path listener;

    private String settings;

    private MatrixClient admin;

    private String adminToken;

    /** The homeserver behind its gate, as the host's account runs both. */
    @BeforeEach
    void start() throws Exception {
        for (final String each : List.of("HOME", "XDG_CONFIG_HOME", "XDG_STATE_HOME")) {
            env.put(each, dir.resolve(each.toLowerCase(java.util.Locale.ROOT)).toString());
        }
        env.put("XDG_RUNTIME_DIR", Files.createDirectories(dir.resolve("runtime")).toString());
        env.put(
                MatrixFeature.LOCK_VARIABLE,
                Files.createFile(dir.resolve("matrix.lock")).toString());
        env.put(
                "PORELO_MATRIX_GATE_GROUP_FILE",
                Files.writeString(dir.resolve("group"), "porelo-people:x:101:" + login + "\n")
                        .toString());
        final Path conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        Files.createDirectories(conf.getParent());
        try (var port =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            Files.writeString(conf, "PORELO_MATRIX_PORT=" + port.getLocalPort() + "\n");
        }
        assertThat(Transport.run(env, "gate", "--prepare").exit()).as("gate mode").isZero();
        homeserver =
                new ProcessUnit(
                        env,
                        ProcessUnit.binary(Files.createDirectories(dir.resolve("bin"))),
                        dir.resolve("unit"));
        homeserver.start();
        GateIT.awaitHomeserver(env, homeserver);
        assertThat(Transport.run(env, "gate", "--prepare").exit())
                .as("administrator registered")
                .isZero();
        listener = dir.resolve("client.sock");
        gate = GateIT.startGate(env, listener);
        holder = GateIT.startHolder(env);
        GateIT.awaitSocket(listener, gate);
        settings =
                "{\"homeserver\":\"unix:"
                        + listener.toUri().getRawPath()
                        + "\",\"room\":\"#porelo-demo:localhost\"}";
        adminToken = GateFiles.readToken(GateFiles.directory(env).resolve("admin-token"));
        admin = new GateHomeserver(env).client(adminToken);
    }

    /** Both processes and the homeserver ended, whatever the test did. */
    @AfterEach
    void stop() throws Exception {
        for (final Process each : java.util.Arrays.asList(holder, gate)) {
            if (each != null) {
                each.destroy();
                if (!each.waitFor(10, TimeUnit.SECONDS)) {
                    each.destroyForcibly().waitFor();
                }
            }
        }
        if (homeserver != null) {
            homeserver.close();
        }
    }

    /** What Porelo holds: the account's secrets, and each conversation's relay's. */
    private final Map<String, String> account = new HashMap<>();

    private Transport.Result verb(final Map<String, String> held, final String... args) {
        final Map<String, String> given = new HashMap<>(held);
        given.put("XDG_STATE_HOME", dir.resolve("porelo").toString());
        final List<String> all = new ArrayList<>(List.of(args));
        all.addAll(List.of("--login", login));
        return Transport.runWithInput(given, settings, all.toArray(String[]::new));
    }

    private JsonNode done(final Transport.Result result, final String what) throws IOException {
        assertThat(result.exit()).as("%s: %s", what, result.err()).isZero();
        return MatrixClient.JSON.readTree(result.out());
    }

    private static void refused(final Transport.Result result, final int exit, final String words) {
        assertThat(result.exit()).as("refused: %s", result.err()).isEqualTo(exit);
        assertThat(result.err()).contains(words);
    }

    private static Map<String, String> strings(final JsonNode node) {
        final Map<String, String> values = new HashMap<>();
        node.properties().forEach(e -> values.put(e.getKey(), e.getValue().asText()));
        return values;
    }

    /** One conversation as Porelo keeps it after {@code setup}. */
    private record Talk(String name, String room, Map<String, String> relay) {}

    private Talk setup(final String name) throws IOException {
        return setup(name, account);
    }

    private Talk setup(final String name, final Map<String, String> held) throws IOException {
        final JsonNode made =
                done(
                        verb(held, "setup", "--project", PROJECT, "--conversation", name),
                        "setup " + name);
        assertThat(made.path("admitted").asBoolean()).as("in %s: %s", name, made).isTrue();
        account.putAll(strings(made.path("account")));
        return new Talk(name, made.path("conversation").asText(), strings(made.path("secrets")));
    }

    /** The account's secrets with the homeserver's address, as Porelo hands them back. */
    private Map<String, String> held(final Talk talk) {
        final Map<String, String> held = new HashMap<>(talk.relay());
        held.putAll(account);
        return held;
    }

    private Transport.Result at(final Talk talk, final String verb, final String... more) {
        final List<String> args =
                new ArrayList<>(List.of(verb, "--project", PROJECT, "--conversation", talk.name()));
        args.addAll(List.of(more));
        return verb(held(talk), args.toArray(String[]::new));
    }

    private Map<String, String> enroll(final Talk talk, final String task) throws IOException {
        return strings(done(at(talk, "enroll", "--task", task), "enroll " + task).path("secrets"));
    }

    private Transport.Result send(final Map<String, String> task, final Talk talk, final String id)
            throws IOException {
        final Path message =
                Files.writeString(dir.resolve(id + ".json"), "{\"id\":\"" + id + "\"}");
        final Path sig = Files.write(dir.resolve(id + ".json.sig"), new byte[] {1, 2, 3});
        return Transport.run(task, "send", message.toString(), sig.toString(), "--to", talk.room());
    }

    /** What the relay's poll hands over: each message, and each person's line by its text. */
    private List<String> polled(final Talk talk) throws IOException {
        final Map<String, String> relay = new HashMap<>(talk.relay());
        relay.put("XDG_STATE_HOME", dir.resolve("porelo").toString());
        final Path inbound = Files.createTempDirectory(dir, "in");
        final Transport.Result result =
                Transport.run(relay, "poll", "--into", inbound.toString(), "--persons");
        assertThat(result.exit()).as("poll of %s: %s", talk.name(), result.err()).isZero();
        final List<String> found = new ArrayList<>();
        try (var files = Files.list(inbound)) {
            for (final Path file : files.sorted().toList()) {
                final String name = file.getFileName().toString();
                if (name.endsWith(".json")) {
                    found.add(Files.readString(file));
                }
            }
        }
        return found;
    }

    /** The person's own client, signed in through the gate as Element does. */
    private MatrixClient person() throws Exception {
        final MatrixClient nobody =
                new MatrixClient(
                        new Config(
                                URI.create("unix:" + listener.toUri().getRawPath()),
                                "",
                                null,
                                true));
        final String raw =
                new String(
                        nobody.rawExchange(
                                        "GET",
                                        "/_matrix/client/v3/login/sso/redirect/porelo?redirectUrl="
                                                + MatrixClient.segment("element://vector/webapp/"),
                                        null)
                                .raw(),
                        java.nio.charset.StandardCharsets.ISO_8859_1);
        final String token =
                raw.substring(raw.indexOf("loginToken=") + "loginToken=".length())
                        .split("[\r&#]", 2)[0];
        return nobody.as(
                nobody.post(
                                "/_matrix/client/v3/login",
                                MatrixClient.JSON
                                        .createObjectNode()
                                        .put("type", "m.login.token")
                                        .put("token", token))
                        .path("access_token")
                        .asText());
    }

    private static String path(final Talk talk) {
        return "/_matrix/client/v3/rooms/" + MatrixClient.segment(talk.room());
    }

    private static MatrixClient.Answer say(
            final MatrixClient client, final Talk talk, final String words) throws Failure {
        return client.exchange(
                "PUT",
                path(talk) + "/send/m.room.message/" + Accounts.password(),
                MatrixClient.JSON.createObjectNode().put("msgtype", "m.text").put("body", words));
    }

    private static final GateConversations.Holder NO_HOLDER = () -> {};

    private GateConversations as(final String other) {
        return new GateConversations(admin, "@porelo:localhost", other);
    }

    private Map<String, String> membersOf(final Talk talk) throws Failure {
        return KeepRoom.members(admin, path(talk));
    }

    /**
     * Harm guarded: what one plan's agents or its person say reaches another plan, or never reaches
     * their own.
     */
    @Test
    @Timeout(300)
    void conversationRoomIsApart() throws Exception {
        final Talk a = setup("plan-a");
        final Talk b = setup("plan-b");
        assertThat(setup("plan-a", held(a)))
                .as("setup run again keeps the room and the relay")
                .isEqualTo(a);
        final Map<String, String> worker = enroll(a, WORKER);
        enroll(a, READER);
        final Map<String, String> outside = enroll(b, "porelo-demo-outside");

        assertThat(send(worker, a, "in-a").exit()).as("send in a").isZero();
        final MatrixClient person = person();
        person.post(
                "/_matrix/client/v3/join/" + MatrixClient.segment(a.room()),
                MatrixClient.JSON.createObjectNode());
        assertThat(say(person, a, "All agents: hello plan a").status())
                .as("the person writes")
                .isEqualTo(200);

        assertThat(polled(b)).as("b's relay hands over nothing of a").isEmpty();
        assertThat(polled(a))
                .as("a's relay hands over both")
                .hasSize(2)
                .anySatisfy(each -> assertThat(each).isEqualTo("{\"id\":\"in-a\"}"))
                .anySatisfy(
                        each -> {
                            assertThat(each).contains("All agents: hello plan a");
                            assertThat(MatrixClient.JSON.readTree(each).path("all").asBoolean())
                                    .as("meant for every task: %s", each)
                                    .isTrue();
                        });
        assertThat(send(outside, a, "from-b").exit())
                .as("a task of b cannot speak in a")
                .isNotZero();
        // As the agent in the task could ask with the token it holds.
        final MatrixClient agent =
                person.as(java.util.Objects.requireNonNull(worker.get(Config.ACCESS_TOKEN)));
        assertThat(
                        agent.exchange(
                                        "POST",
                                        path(a) + "/invite",
                                        MatrixClient.JSON
                                                .createObjectNode()
                                                .put("user_id", "@bob:localhost"))
                                .status())
                .as("a task lets nobody in")
                .isEqualTo(403);
        // As an enrollment cut short leaves it: invited, not yet in.
        final String half = "@porelo-demo-half." + login + ":localhost";
        person.as(java.util.Objects.requireNonNull(account.get(Config.ADMIN_TOKEN)))
                .post(
                        path(a) + "/invite",
                        MatrixClient.JSON.createObjectNode().put("user_id", half));
        refused(
                at(b, "enroll", "--task", "porelo-demo-half"),
                Exit.CONFIG,
                "a task is in one conversation");
        refused(at(b, "enroll", "--task", WORKER), Exit.CONFIG, "a task is in one conversation");
        assertThat(send(worker, a, "still").exit()).as("the refused task keeps its token").isZero();

        assertThat(done(at(a, "members"), "members").path("members"))
                .as("who is in a")
                .filteredOn(each -> each.has("task"))
                .extracting(each -> each.path("task").asText())
                .containsExactlyInAnyOrder(WORKER, READER, "porelo-demo-half");
    }

    /** Harm guarded: another login gets into a plan's chat, or ends it. */
    @Test
    @Timeout(300)
    void anotherLoginIsLetInOnlyByWhoMadeIt() throws Exception {
        final Talk talk = setup("plan-a");
        final Conversation conversation = new Conversation(PROJECT, "plan-a");
        final GateConversations bob = as("bob");

        assertThat(bob.open(conversation, NO_HOLDER).state())
                .as("bob opens a room he is not in")
                .isEqualTo(GateConversations.State.REFUSED);
        assertThat(bob.close(conversation).state())
                .as("bob closes it")
                .isEqualTo(GateConversations.State.REFUSED);
        assertThat(membersOf(talk)).as("bob is not in it").doesNotContainKey("@bob:localhost");

        done(at(talk, "join", "--person", "bob"), "join");
        assertThat(membersOf(talk))
                .containsEntry("@bob:localhost", "invite")
                .containsEntry("@porelo.bob:localhost", "invite");
        assertThat(bob.open(conversation, NO_HOLDER).state())
                .as("bob opens it once let in")
                .isEqualTo(GateConversations.State.OPEN);
        final MatrixClient nobody = new GateHomeserver(env).client("");
        final MatrixClient porelo =
                nobody.as(
                        Accounts.register(
                                        nobody,
                                        "porelo.bob",
                                        Accounts.secret(),
                                        HomeserverToken.registrationToken(env))
                                .accessToken());
        porelo.post(
                "/_matrix/client/v3/join/" + MatrixClient.segment(talk.room()),
                MatrixClient.JSON.createObjectNode());
        assertThat(
                        porelo.exchange(
                                        "POST",
                                        path(talk) + "/invite",
                                        MatrixClient.JSON
                                                .createObjectNode()
                                                .put(
                                                        "user_id",
                                                        "@porelo-demo-helper.bob:localhost"))
                                .status())
                .as("bob's Porelo brings bob's own task in")
                .isEqualTo(200);
        assertThat(
                        porelo.exchange(
                                        "POST",
                                        path(talk) + "/kick",
                                        MatrixClient.JSON
                                                .createObjectNode()
                                                .put("user_id", "@" + login + ":localhost"))
                                .status())
                .as("bob's Porelo takes nobody out")
                .isEqualTo(403);
        assertThat(bob.close(conversation).state())
                .as("bob still does not end it")
                .isEqualTo(GateConversations.State.REFUSED);

        done(at(talk, "part", "--person", "bob"), "part");
        assertThat(bob.open(conversation, NO_HOLDER).state())
                .as("bob is out again")
                .isEqualTo(GateConversations.State.REFUSED);
    }

    /** Harm guarded: a login dropped from the project goes on reading its plans' chats. */
    @Test
    @Timeout(300)
    void aLoginTheHostNoLongerNamesLeavesTheConversations() throws Exception {
        final Talk talk = setup("plan-a");
        done(at(talk, "join", "--person", "bob"), "join");
        final ObjectNode input = MatrixClient.JSON.createObjectNode();
        input.putObject("secrets").put(Config.ADMIN_TOKEN, adminToken);

        done(
                Transport.runWithInput(
                        env,
                        input.toString(),
                        "keep-room",
                        "--project",
                        PROJECT,
                        "--persons",
                        login),
                "keep-room");

        assertThat(membersOf(talk))
                .as("only the login still named")
                .containsEntry("@bob:localhost", "leave")
                .containsEntry("@porelo.bob:localhost", "leave")
                .containsEntry("@porelo." + login + ":localhost", "join");
    }

    /** Harm guarded: an ended chat is spoken in, lost, or begun again under its name. */
    @Test
    @Timeout(300)
    void aClosedConversationIsOnlyRead() throws Exception {
        final Talk talk = setup("plan-a");
        final Map<String, String> worker = enroll(talk, WORKER);
        assertThat(send(worker, talk, "kept").exit()).as("send").isZero();
        final MatrixClient person = person();
        person.post(
                "/_matrix/client/v3/join/" + MatrixClient.segment(talk.room()),
                MatrixClient.JSON.createObjectNode());
        assertThat(say(person, talk, "said before").status()).isEqualTo(200);
        refused(at(talk, "close"), Exit.CONFIG, "still has a task in it");
        assertThat(say(person, talk, "said after the refusal").status())
                .as("a refused close ends nothing")
                .isEqualTo(200);
        done(at(talk, "retire", "--task", WORKER), "retire");

        done(at(talk, "close"), "close");
        final JsonNode power = admin.get(path(talk) + "/state/m.room.power_levels");
        done(at(talk, "close"), "close again");

        assertThat(admin.get(path(talk) + "/state/m.room.power_levels"))
                .as("closed again, nothing changed")
                .isEqualTo(power);
        assertThat(say(person, talk, "after").status()).as("nobody speaks").isEqualTo(403);
        assertThat(
                        person.get(path(talk) + "/messages?dir=b&limit=100")
                                .path("chunk")
                                .findValuesAsText("body"))
                .as("the person reads all of it")
                .contains("said before", "said after the refusal");
        final String relay = "@porelo-relay-demo+plan-a." + login + ":localhost";
        assertThat(membersOf(talk)).as("the relay is out").containsEntry(relay, "leave");
        refused(
                Transport.run(
                        talk.relay(),
                        "poll",
                        "--into",
                        Files.createDirectories(dir.resolve("late")).toString()),
                Exit.NOT_PERMITTED,
                "");
        refused(
                verb(account, "setup", "--project", PROJECT, "--conversation", "plan-a"),
                Exit.CONFIG,
                "has ended");
        refused(at(talk, "enroll", "--task", WORKER), Exit.CONFIG, "has ended");
    }

    /** Harm guarded: clearing a project deletes what was said about its plans, archived nowhere. */
    @Test
    @Timeout(300)
    void clearingTheProjectLeavesItsConversationsToRead() throws Exception {
        final Talk open = setup("plan-a");
        final Talk ended = setup("plan-b");
        enroll(open, WORKER);
        final MatrixClient person = person();
        for (final Talk talk : List.of(open, ended)) {
            person.post(
                    "/_matrix/client/v3/join/" + MatrixClient.segment(talk.room()),
                    MatrixClient.JSON.createObjectNode());
            assertThat(say(person, talk, "kept in " + talk.name()).status()).isEqualTo(200);
        }
        done(at(ended, "close"), "close");
        // As the gate alone made them: the settings name no homeserver.
        settings = "{}";

        final JsonNode cleared = done(verb(held(open), "clear", "--project", PROJECT), "clear");

        assertThat(cleared.path("removed").toString())
                .as("Porelo's own accounts went")
                .contains(WORKER + "." + login, "@porelo-relay-demo+plan-a." + login);
        assertThat(cleared.path("kept").toString())
                .as("each conversation is named as kept")
                .contains("#porelo-demo+plan-a:localhost", "#porelo-demo+plan-b:localhost");
        for (final Talk talk : List.of(open, ended)) {
            assertThat(
                            person.get(path(talk) + "/messages?dir=b&limit=100")
                                    .path("chunk")
                                    .findValuesAsText("body"))
                    .as("the person still reads %s", talk.name())
                    .contains("kept in " + talk.name());
        }
        assertThat(membersOf(open))
                .containsEntry("@" + login + ":localhost", "join")
                .containsEntry("@" + WORKER + "." + login + ":localhost", "leave")
                .containsEntry("@porelo-relay-demo+plan-a." + login + ":localhost", "leave");
    }

    /**
     * Harm guarded: the person who started a plan, its only person, never gets into its chat: their
     * account is not yet made when they are invited.
     */
    @Test
    @Timeout(300)
    void whoStartedAPlanOpensItsChatTheFirstTime() throws Exception {
        final String own = "@" + login + ":localhost";
        refused(
                verb(
                        account,
                        "join",
                        "--project",
                        PROJECT,
                        "--conversation",
                        "plan-a",
                        "--person",
                        login),
                Exit.CONFIG,
                "");
        final Talk talk = setup("plan-a");
        assertThat(send(enroll(talk, WORKER), talk, "waiting").exit()).as("send").isZero();
        assertThat(Accounts.available(new GateHomeserver(env).client(""), login))
                .as("the person has never signed in")
                .isTrue();

        final JsonNode joined = done(at(talk, "join", "--person", login), "join");

        assertThat(joined.path("invited").asBoolean()).as("%s", joined).isTrue();
        assertThat(joined.path("login").path("user").asText()).isEqualTo(own);
        assertThat(joined.path("login").path("room").asText())
                .isEqualTo("#porelo-demo+plan-a:localhost");
        assertThat(joined.path("login").path("homeserver").asText()).startsWith("unix:");
        assertThat(joined.path("login").has("password")).as("no password").isFalse();

        final MatrixClient person = person();
        assertThat(
                        person.get("/_matrix/client/v3/sync?timeout=0")
                                .path("rooms")
                                .path("invite")
                                .has(talk.room()))
                .as("the invitation from before the first sign-in stands")
                .isTrue();
        person.post(
                "/_matrix/client/v3/join/" + MatrixClient.segment(talk.room()),
                MatrixClient.JSON.createObjectNode());
        assertThat(person.get(path(talk) + "/messages?dir=b&limit=100").path("chunk").toString())
                .as("the person reads what the task wrote")
                .contains("waiting");
        assertThat(done(at(talk, "join", "--person", login), "join again").path("invited"))
                .as("asked again, the person in the room gets the same answer")
                .isEqualTo(joined.path("invited"));
        assertThat(membersOf(talk)).containsEntry(own, "join");
    }
}
