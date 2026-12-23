package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * A conversation copied off one machine's homeserver and put back on another's, against the real
 * homeserver in gate mode, as the homeserver account runs it: each machine is a directory of its
 * own, with its own configuration, state and database. The copy holds the database, not the gate's
 * administrator token, which the operator puts back, nor the tokens Porelo kept; the relay's poll
 * runs in the account whose state the copy holds.
 */
class KeepIT {

    private static final String PROJECT = "demo";

    private static final String CONVERSATION = "plan-a";

    private final String login = System.getProperty("user.name");

    @TempDir private Path dir;

    private Path binary;

    private final List<GateIT.Gated> machines = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException, InterruptedException {
        binary = ProcessUnit.binary(Files.createDirectories(dir.resolve("bin")));
    }

    @AfterEach
    void tearDown() throws Exception {
        for (final GateIT.Gated machine : machines) {
            machine.close();
        }
    }

    /**
     * A machine's homeserver account, its gate on the one socket path every machine's has, so the
     * relay's poll position names the same homeserver on each.
     */
    private Map<String, String> machine(final String name) throws IOException {
        return GateIT.homeserverAccount(Files.createDirectories(dir.resolve(name)), login);
    }

    private ProcessUnit unit(final Map<String, String> env, final String name) {
        return new ProcessUnit(env, binary, dir.resolve(name).resolve("unit"));
    }

    private GateIT.Gated start(final Map<String, String> env, final ProcessUnit unit)
            throws Exception {
        // What an earlier machine's gate left there; the new gate binds the path anew.
        Files.deleteIfExists(dir.resolve("client.sock"));
        final GateIT.Gated gated =
                GateIT.Gated.start(
                        env, unit, dir.resolve("client.sock"), Path.of(env.get("XDG_STATE_HOME")));
        machines.add(gated);
        return gated;
    }

    private static Map<String, String> strings(final JsonNode node) {
        final Map<String, String> values = new HashMap<>();
        node.properties().forEach(e -> values.put(e.getKey(), e.getValue().asText()));
        return values;
    }

    private static JsonNode setup(final GateIT.Gated gated, final Map<String, String> held)
            throws IOException {
        final Transport.Result result =
                gated.verb(held, "setup", "--project", PROJECT, "--conversation", CONVERSATION);
        assertThat(result.exit()).as("setup: %s", result.err()).isEqualTo(Exit.OK);
        final JsonNode setup = MatrixClient.JSON.readTree(result.out());
        assertThat(setup.path("admitted").asBoolean()).as("admitted: %s", setup).isTrue();
        return setup;
    }

    private void send(final Map<String, String> task, final String room, final String message)
            throws IOException {
        final Path file = Files.writeString(dir.resolve("out"), message, StandardCharsets.UTF_8);
        final Path sig = Files.write(dir.resolve("out.sig"), new byte[] {1, 2, 3});
        final Transport.Result result =
                Transport.run(task, "send", file.toString(), sig.toString(), "--to", room);
        assertThat(result.exit()).as("send: %s", result.err()).isEqualTo(Exit.OK);
    }

    /**
     * One poll of the relay into a fresh directory, in the homeserver account's state; answers the
     * messages, oldest first.
     */
    private List<String> poll(final GateIT.Gated gated, final JsonNode setup, final String name)
            throws IOException {
        final Map<String, String> relay = strings(setup.path("secrets"));
        relay.put("XDG_STATE_HOME", gated.state().toString());
        final Path inbound = Files.createDirectories(dir.resolve(name));
        final Transport.Result result = Transport.run(relay, "poll", "--into", inbound.toString());
        assertThat(result.exit()).as("poll: %s", result.err()).isEqualTo(Exit.OK);
        try (Stream<Path> files = Files.list(inbound)) {
            final List<String> messages = new ArrayList<>();
            for (final Path file :
                    files.filter(f -> f.getFileName().toString().endsWith(".json"))
                            .sorted()
                            .toList()) {
                messages.add(Files.readString(file, StandardCharsets.UTF_8));
            }
            return messages;
        }
    }

    /**
     * The first machine: the conversation set up, a task in it, one message polled and one not yet.
     */
    private record First(
            GateIT.Gated gated, JsonNode setup, Map<String, String> task, String room) {}

    private First first() throws Exception {
        final Map<String, String> env = machine("a");
        GateIT.prepareGateMode(env);
        final GateIT.Gated gated = start(env, unit(env, "a"));
        final JsonNode setup = setup(gated, Map.of());
        final Map<String, String> held = strings(setup.path("account"));
        held.putAll(strings(setup.path("secrets")));
        final Transport.Result enrolled =
                gated.verb(
                        held,
                        "enroll",
                        "--project",
                        PROJECT,
                        "--conversation",
                        CONVERSATION,
                        "--task",
                        "porelo-demo-worker");
        assertThat(enrolled.exit()).as("enroll: %s", enrolled.err()).isEqualTo(Exit.OK);
        final Map<String, String> task =
                strings(MatrixClient.JSON.readTree(enrolled.out()).path("secrets"));
        final String room = setup.path("conversation").asText();
        send(task, room, "handed over before the copy");
        assertThat(poll(gated, setup, "first-inbound"))
                .as("the relay's poll on the first machine")
                .containsExactly("handed over before the copy");
        send(task, room, "sent before the copy, not yet handed over");
        return new First(gated, setup, task, room);
    }

    @Test
    @Timeout(600)
    @DisplayName(
            "restored on a new machine, the conversation goes on: setup with the login's secret takes"
                    + " it back, the tokens of the copy are refused, and the relay hands over only"
                    + " what it had not")
    void theConversationOutlivesTheMachine() throws Exception {
        final First first = first();
        final Path copy = Files.createDirectories(dir.resolve("copy"));
        final JsonNode backup =
                Keep.backup(
                        copy,
                        first.gated().env(),
                        first.gated().homeserver(),
                        Keep.BACKUP_WAIT,
                        System.err);
        assertThat(backup.path("backup").asLong()).as("the backup's id").isPositive();
        send(first.task(), first.room(), "sent after the copy");
        final String adminToken = first.gated().adminToken();
        first.gated().close();
        machines.remove(first.gated());

        final Map<String, String> env = machine("b");
        final ProcessUnit unit = unit(env, "b");
        final JsonNode restored = Keep.restore(copy, env, unit, System.err);
        assertThat(restored.path("restore").asLong())
                .as("the backup restored")
                .isEqualTo(backup.path("backup").asLong());
        assertThat(Transport.run(env, "gate", "--prepare").exit())
                .as("gate mode on the restored homeserver")
                .isZero();
        // As the operator puts it back: the copy does not hold it.
        GateFiles.write(GateFiles.directory(env).resolve("admin-token"), adminToken, false);
        final GateIT.Gated second = start(env, unit);

        final Map<String, String> secret =
                Map.of(
                        Config.MACHINE_SECRET,
                        first.setup().path("account").path(Config.MACHINE_SECRET).asText());
        final JsonNode setup = setup(second, secret);
        assertThat(setup.path("conversation").asText())
                .as("the same room, found again")
                .isEqualTo(first.room());
        assertThat(poll(second, setup, "second-inbound"))
                .as("only what the first machine's relay had not handed over, once")
                .containsExactly("sent before the copy, not yet handed over");
        assertThat(
                        second.direct(
                                        first.setup()
                                                .path("account")
                                                .path(Config.ADMIN_TOKEN)
                                                .asText())
                                .exchange(
                                        RawAsk.of("GET", "/_matrix/client/v3/account/whoami"), null)
                                .status())
                .as("the login's token of the first machine, restored with the copy")
                .isEqualTo(401);
        assertThat(
                        second.direct(
                                        first.setup()
                                                .path("secrets")
                                                .path(Config.ACCESS_TOKEN)
                                                .asText())
                                .exchange(
                                        RawAsk.of("GET", "/_matrix/client/v3/account/whoami"), null)
                                .status())
                .as("the relay's token of the first machine, restored with the copy")
                .isEqualTo(401);
    }

    @Test
    @Timeout(600)
    @DisplayName(
            "without the restore, the new machine's setup makes a new room and nothing of the old"
                    + " one is handed over")
    void withoutTheRestoreTheRoomIsGone() throws Exception {
        final First first = first();
        first.gated().close();
        machines.remove(first.gated());

        final Map<String, String> env = machine("b");
        GateIT.prepareGateMode(env);
        final GateIT.Gated second = start(env, unit(env, "b"));
        final JsonNode setup = setup(second, strings(first.setup().path("account")));
        assertThat(setup.path("conversation").asText())
                .as("a room of the new machine's own")
                .isNotEqualTo(first.room());
        assertThat(poll(second, setup, "second-inbound")).as("nothing of the old room").isEmpty();
    }

    @Test
    @Timeout(600)
    @DisplayName("a restore where a database is already leaves it as it is and says present")
    void restoreOverADatabaseRestoresNothing() throws Exception {
        final First first = first();
        final GateIT.Gated gated = first.gated();
        final Path copy = Files.createDirectories(dir.resolve("copy"));
        Keep.backup(copy, gated.env(), gated.homeserver(), Keep.BACKUP_WAIT, System.err);
        send(first.task(), first.room(), "sent after the copy");
        gated.homeserver().stop();

        assertThat(
                        Keep.restore(copy, gated.env(), gated.homeserver(), System.err)
                                .path("restore")
                                .asText())
                .isEqualTo("present");
        assertThat(gated.homeserver().runs()).as("runs of the homeserver's own").isZero();
        assertThat(Keep.restored(gated.env())).as("a marker").isFalse();

        gated.homeserver().start();
        GateIT.awaitHomeserver(gated.env(), gated.homeserver());
        assertThat(poll(gated, first.setup(), "again"))
                .as("the database as it was, the message after the copy in it")
                .containsExactly(
                        "sent before the copy, not yet handed over", "sent after the copy");
    }
}
