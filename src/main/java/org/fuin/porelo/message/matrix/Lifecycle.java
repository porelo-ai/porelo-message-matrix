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
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The verbs by which Porelo has the transport make what a project's conversation needs - {@code
 * setup}, {@code enroll}, {@code retire}, {@code join} and {@code part} - and take it away again,
 * {@code clear}. Porelo hands each the project's settings and the secrets it kept on stdin, which
 * {@link Input} turns into the settings and the environment read here, and keeps what it prints
 * without reading it. Each verb's use case is its service's; this is the dispatch and the option
 * parsing.
 */
final class Lifecycle {

    /** A verb's options, checked: each verb's service takes its own, holding only what it uses. */
    sealed interface Request
            permits SetupService.Request,
                    EnrollService.Request,
                    RetireService.Request,
                    JoinService.Request,
                    PartService.Request,
                    ClearService.Request,
                    MembersService.Request,
                    ConversationService.Request {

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

    static final String DEFAULT_PROJECT = "default";

    private static final Set<String> ABOUT_A_ROOM = Set.of("setup", "enroll", "join", "members");

    private Lifecycle() {}

    static void run(
            final String verb,
            final List<String> args,
            final Map<String, String> env,
            final InputStream in,
            final PrintStream out,
            final PrintStream err,
            final Unit unit)
            throws Failure {
        if ("clear".equals(verb) && !args.contains("--project")) {
            if (!args.isEmpty()) {
                if (args.size() != 2 || !"--login".equals(args.getFirst())) {
                    throw LifecycleOptions.usage(verb);
                }
                Login.name(args.get(1));
            }
            // The account's own homeserver does not suffix its accounts with a login.
            out.println(
                    written(
                            new ClearService(
                                            Held.from(env),
                                            new EnvironmentHomeserver(env, unit, err))
                                    .whole()));
            return;
        }
        final Request options = LifecycleOptions.request(verb, args);
        final Settings read = Settings.read(in);
        final Settings settings;
        if (options instanceof ConversationService.Request) {
            settings = read.behindTheGate(Path.of(Describe.CLIENT_SOCKET));
        } else {
            refuseARoomForTheDefaultProject(verb, options.project());
            settings = read;
        }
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
        // After setup, the verbs reach the homeserver Porelo kept from it, which must be loopback
        // too.
        final String kept = env.get(Config.HOMESERVER);
        if (options.loopbackOnly() && !"setup".equals(verb) && kept != null) {
            final URI url = Config.homeserver(kept);
            if (!loopback(url)) {
                throw new Failure(
                        Exit.CONFIG,
                        "the project may reach only this machine's loopback, and its homeserver is "
                                + Config.shown(url));
            }
        }
        final Held held = Held.from(env);
        final OwnHomeserver home = new EnvironmentHomeserver(env, unit, err);
        out.println(written(answer(options, settings, held, home)));
    }

    /** The verb's service, given its own request. */
    static Answer answer(
            final Request request,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        // A homeserver the settings name is the machine's, behind its gate, where only a
        // conversation has rooms; there is no other homeserver to make a project's room on. clear
        // takes this login's accounts out of the project's conversations there.
        if (settings.homeserver() != null
                && !(request instanceof ConversationService.Request)
                && !(request instanceof ClearService.Request)) {
            throw new Failure(Exit.CONFIG, Settings.HOMESERVER_ONLY_FOR_A_CONVERSATION);
        }
        return switch (request) {
            case SetupService.Request setup -> new SetupService(held, home).answer(setup, settings);
            case EnrollService.Request enroll ->
                    new EnrollService(held, home).answer(enroll, settings);
            case RetireService.Request retire ->
                    new RetireService(held, home).answer(retire, settings);
            case JoinService.Request join -> new JoinService(held, home).answer(join, settings);
            case PartService.Request part -> new PartService(held, home).answer(part, settings);
            case ClearService.Request clear -> new ClearService(held, home).answer(clear, settings);
            case MembersService.Request members ->
                    new MembersService(held, home).answer(members, settings);
            case ConversationService.Request conversation ->
                    new ConversationService(held, home).answer(conversation, settings);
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
            case SetupService.Answer.Local local -> {
                node.putObject("account").put(Config.ADMIN_TOKEN, local.adminToken());
                putAll(node.putObject("secrets"), local.secrets());
                node.put("conversation", local.conversation());
                node.putArray("reaches").add(local.reaches());
            }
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
            case JoinService.Answer.Token token -> {
                node.putObject("login").put("user", token.user()).put("room", token.room());
                node.putObject("secrets").put(Config.ACCESS_TOKEN, token.accessToken());
            }
            case JoinService.Answer.Password login -> {
                login(node, login.where(), login.user(), login.room(), login.password());
                node.put("shown", login.shown());
            }
            case JoinService.Answer.Invited invited -> {
                login(node, invited.where(), invited.user(), invited.room(), null);
                node.put("invited", true);
                node.put("shown", invited.shown());
            }
            case PartService.Answer.Absent _ -> {
                // Not in the room: nothing was done.
            }
            case PartService.Answer.Removed removed -> node.put("removed", removed.id());
            case PartService.Answer.Kept kept -> node.put("kept", kept.id()).put("why", kept.why());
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
            final String room,
            @Nullable final String password) {
        final ObjectNode login =
                node.putObject("login")
                        .put("homeserver", where.homeserver())
                        .put("user", user)
                        .put("room", room);
        if (password != null) {
            login.put("password", password);
        }
        login.put("loopback", Boolean.toString(where.loopback()));
        if (where.loopback()) {
            login.put("port", Integer.toString(where.port()));
        }
    }

    private static void putAll(final ObjectNode node, final Map<String, String> values) {
        values.forEach(node::put);
    }

    /** {@code retire}, {@code part} and {@code clear} stay open, so a leftover can still go. */
    private static void refuseARoomForTheDefaultProject(final String verb, final String project)
            throws Failure {
        if (DEFAULT_PROJECT.equals(project) && ABOUT_A_ROOM.contains(verb)) {
            throw new Failure(
                    Exit.CONFIG,
                    verb
                            + " refused: the project "
                            + DEFAULT_PROJECT
                            + " has no conversation, so it has no room and no account in one");
        }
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
