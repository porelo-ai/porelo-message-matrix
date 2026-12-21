package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The verbs by which Porelo has the transport make what a project's conversation needs on this
 * machine's homeserver, behind its gate - {@code setup}, {@code enroll}, {@code retire}, {@code
 * join}, {@code part}, {@code members} and {@code close}, each with {@code --conversation} - and
 * take a login's accounts out of a project's conversations again, {@code clear}. Porelo hands each
 * the project's settings and the secrets it kept on stdin, which {@link Input} turns into the
 * settings and the environment read here, and keeps what it prints without reading it. Each verb's
 * use case is its service's; this is the dispatch and the option parsing.
 */
final class Lifecycle {

    /** A verb's options, checked: each verb's service takes its own, holding only what it uses. */
    sealed interface Request permits ClearService.Request, ConversationService.Request {

        String project();

        /** Whether the project may reach only this machine's loopback; never for some verbs. */
        default boolean loopbackOnly() {
            return false;
        }
    }

    /** What a verb's service answers; only {@link #written} turns it into what Porelo keeps. */
    sealed interface Answer
            permits SetupService.Answer,
                    EnrollService.Answer,
                    RetireService.Answer,
                    JoinService.Answer,
                    PartService.Answer,
                    ClearService.Answer,
                    MembersService.Answer,
                    ConversationService.Closed {}

    static final List<String> VERBS =
            List.of("setup", "enroll", "retire", "join", "part", "clear", "members", "close");

    private Lifecycle() {}

    static void run(
            final String verb,
            final List<String> args,
            final Map<String, String> env,
            final InputStream in,
            final PrintStream out)
            throws Failure {
        final Request options = LifecycleOptions.request(verb, args);
        final Settings read = Settings.read(in);
        // clear takes out what a login left, and so runs where the homeserver is gone too.
        final Settings settings =
                options instanceof ConversationService.Request
                        ? read.behindTheGate(Path.of(Describe.CLIENT_SOCKET))
                        : read;
        // An offline project may reach this machine's loopback and nothing else - refused before
        // any request.
        if (options.loopbackOnly()
                && settings.homeserver() != null
                && !loopback(settings.homeserver())) {
            throw new Failure(
                    Exit.CONFIG,
                    "the project may reach only this machine's loopback, and its homeserver is "
                            + Config.shown(settings.homeserver()));
        }
        out.println(
                written(answer(options, settings, Held.from(env), () -> StateDirectory.of(env))));
    }

    /** The verb's service, given its own request. */
    static Answer answer(
            final Request request,
            final Settings settings,
            final Held held,
            final StateDirectory state)
            throws Failure {
        return switch (request) {
            case ClearService.Request clear ->
                    new ClearService(held, state).answer(clear, settings);
            case ConversationService.Request conversation ->
                    new ConversationService(held, state).answer(conversation, settings);
        };
    }

    /** The one line Porelo keeps of a verb's answer, its keys as its contract names them. */
    static String written(final Answer answer) {
        try {
            return MatrixClient.JSON.writeValueAsString(json(answer));
        } catch (final JacksonException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
    }

    private static ObjectNode json(final Answer answer) {
        final ObjectNode node = MatrixClient.JSON.createObjectNode();
        switch (answer) {
            case SetupService.Answer.Admitted admitted -> {
                account(node, admitted.account());
                putAll(node.putObject("secrets"), admitted.secrets());
                node.put("conversation", admitted.conversation());
                node.putArray("reaches").add(admitted.reaches());
                node.put("login", admitted.login());
                node.put("admitted", true);
            }
            case SetupService.Answer.NotAdmitted waiting -> {
                account(node, waiting.account());
                node.put("login", waiting.login());
                node.put("address", waiting.address());
                node.put("room", waiting.room());
                node.put("admitted", false);
            }
            case EnrollService.Answer enrolled -> {
                putAll(node.putObject("secrets"), enrolled.secrets());
                node.put("address", enrolled.address());
                if (enrolled.leaves()) {
                    node.put("leaves", true);
                }
            }
            case RetireService.Answer _ -> {
                // Nothing to keep: the account is gone.
            }
            case JoinService.Answer.Invited invited -> {
                login(node, invited.where(), invited.user(), invited.room());
                node.put("invited", true);
                node.put("shown", invited.shown());
            }
            case PartService.Answer.Absent _ -> {
                // Not in the room: nothing was done.
            }
            case PartService.Answer.Removed removed -> node.put("removed", removed.id());
            case ClearService.Answer cleared -> {
                final ArrayNode removed = node.putArray("removed");
                cleared.removed().forEach(removed::add);
                final ArrayNode kept = node.putArray("kept");
                cleared.kept()
                        .forEach(
                                each ->
                                        kept.addObject()
                                                .put("what", each.what())
                                                .put("why", each.why()));
            }
            case ConversationService.Closed closed -> node.put("closed", closed.room());
            case MembersService.Answer members -> {
                if (members.room() != null) {
                    node.put("room", members.room());
                }
                final ArrayNode list = node.putArray("members");
                for (final MembersService.Row member : members.members()) {
                    final ObjectNode row =
                            list.addObject()
                                    .put("id", member.id())
                                    .put("shown", member.shown())
                                    .put("state", member.state())
                                    .put("kind", member.kind());
                    if (member.task() != null) {
                        row.put("task", member.task());
                    }
                    if (member.login() != null) {
                        row.put("login", member.login());
                    }
                }
            }
        }
        return node;
    }

    private static void account(final ObjectNode node, final SetupService.LoginAccount account) {
        node.putObject("account")
                .put(Config.ADMIN_TOKEN, account.adminToken())
                .put(Config.MACHINE_SECRET, account.machineSecret())
                .put(Config.LOGIN, account.login());
    }

    /** A person's login; the port only where the homeserver is this machine's loopback. */
    private static void login(
            final ObjectNode node,
            final JoinService.Where where,
            final String user,
            final String room) {
        final ObjectNode login =
                node.putObject("login")
                        .put("homeserver", where.homeserver())
                        .put("user", user)
                        .put("room", room);
        login.put("loopback", Boolean.toString(where.loopback()));
        if (where.loopback()) {
            login.put("port", Integer.toString(where.port()));
        }
    }

    private static void putAll(final ObjectNode node, final Map<String, String> values) {
        values.forEach(node::put);
    }

    static boolean loopback(final URI url) {
        final String host = url.getHost();
        return "127.0.0.1".equals(host)
                || "localhost".equals(host)
                || (host != null && host.toLowerCase(Locale.ROOT).endsWith(".localhost"))
                || "[::1]".equals(host)
                || "::1".equals(host);
    }
}
