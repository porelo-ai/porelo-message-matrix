package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The verbs by which Porelo has the transport make what a project's conversation needs - {@code
 * setup}, {@code enroll}, {@code retire}, {@code join} and {@code part} - and take it away again,
 * {@code clear}. Porelo hands each the project's settings and the secrets it kept on stdin, which
 * {@link Input} turns into the settings and the environment read here, and keeps what it prints
 * without reading it. Each verb's use case is its service's; this is the dispatch and the option
 * parsing.
 */
final class Lifecycle {

    static final List<String> VERBS =
            List.of("setup", "enroll", "retire", "join", "part", "clear", "members");

    /** What a project's, a task's or a person's name may be, as part of a Matrix id. */
    /** A project, task or local person name. */
    static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._=-]{0,120}");

    static final String DEFAULT_PROJECT = "default";

    private static final Set<String> ABOUT_A_ROOM = Set.of("setup", "enroll", "join", "members");

    private Lifecycle() {}

    /**
     * A nickname a person gives a task: shown in the room and the direct chat, what @ completes to.
     */
    /** A display name: what enroll --display and a person's name on keep-room's input allow. */
    static final Pattern DISPLAY = Pattern.compile("[^\\p{Cc}\\p{Cf}@:]{1,64}");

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
                    throw usage(verb);
                }
                Login.name(args.get(1));
            }
            // The account's own homeserver does not suffix its accounts with a login.
            print(out, new ClearService(Held.from(env), new OwnHomeserver(env, unit, err)).whole());
            return;
        }
        final LifecycleRequest options = request(verb, args);
        refuseARoomForTheDefaultProject(verb, options.project());
        final Settings settings = Settings.read(in).materialized(env);
        // As loud as the environment's switch: said on every start, so it never goes unnoticed.
        if (!settings.verifyTls()) {
            err.println(Main.NAME + " " + verb + ": " + Settings.VERIFY_OFF_WARNING);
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
        final OwnHomeserver home = new OwnHomeserver(env, unit, err);
        final ObjectNode answer =
                switch (verb) {
                    case "setup" -> new SetupService(held, home).answer(options, settings);
                    case "enroll" -> new EnrollService(held, home).answer(options, settings);
                    case "retire" -> new RetireService(held, home).answer(options, settings);
                    case "join" -> new JoinService(held, home).answer(options, settings);
                    case "part" -> new PartService(held, home).answer(options, settings);
                    case "clear" -> new ClearService(held, home).answer(options, settings);
                    case "members" -> new MembersService(held, home).answer(options, settings);
                    default -> throw new IllegalArgumentException(verb);
                };
        print(out, answer);
    }

    private static void print(final PrintStream out, final ObjectNode answer) {
        try {
            out.println(MatrixClient.JSON.writeValueAsString(answer));
        } catch (final JacksonException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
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

    static LifecycleRequest request(final String verb, final List<String> args) throws Failure {
        String project = null;
        String task = null;
        String person = null;
        boolean reset = false;
        boolean token = false;
        boolean loopbackOnly = false;
        String display = null;
        String login = null;
        final Set<String> given = new HashSet<>();
        for (int i = 0; i < args.size(); i++) {
            final String arg = args.get(i);
            // A flag given twice would drop its first value without a word.
            if (arg.startsWith("--") && !given.add(arg)) {
                throw usage(verb);
            }
            if ("--reset".equals(arg) && "join".equals(verb)) {
                reset = true;
                continue;
            }
            if ("--token".equals(arg) && "join".equals(verb)) {
                token = true;
                continue;
            }
            if ("--loopback-only".equals(arg) && !"retire".equals(verb) && !"clear".equals(verb)) {
                loopbackOnly = true;
                continue;
            }
            if (i + 1 >= args.size()) {
                throw usage(verb);
            }
            final String value = args.get(++i);
            switch (arg) {
                case "--project" -> project = name(value, "--project");
                case "--task" -> task = name(value, "--task");
                case "--person" -> person = name(value, "--person");
                case "--login" -> login = Login.name(value);
                case "--display" -> {
                    if (!("enroll".equals(verb) || "join".equals(verb))) {
                        throw usage(verb);
                    }
                    display = display(value);
                }
                default -> throw usage(verb);
            }
        }
        final boolean ok =
                switch (verb) {
                    case "setup" -> task == null && person == null;
                    case "enroll", "retire" -> task != null && person == null;
                    case "join", "part" -> person != null && task == null;
                    case "clear", "members" -> task == null && person == null;
                    default -> false;
                };
        if (project == null || !ok) {
            throw usage(verb);
        }
        return new LifecycleRequest(
                project, task, person, reset, token, loopbackOnly, display, login);
    }

    static String display(final String value) throws Failure {
        final String nickname = value.strip();
        if (!DISPLAY.matcher(nickname).matches()) {
            throw new Failure(
                    Exit.USAGE,
                    "--display must be 1 to 64 characters, with no control characters, '@' or"
                            + " ':', not '"
                            + value
                            + "'");
        }
        return nickname;
    }

    private static String name(final String value, final String option) throws Failure {
        if (!NAME.matcher(value).matches()) {
            throw new Failure(
                    Exit.USAGE,
                    option
                            + " must be lower-case letters, digits and . _ = - , not '"
                            + value
                            + "'");
        }
        return value;
    }

    private static Failure usage(final String verb) {
        return new Failure(
                Exit.USAGE,
                "usage: "
                        + switch (verb) {
                            case "setup" ->
                                    "setup --project <project> [--login <login>] [--loopback-only]";
                            case "enroll" ->
                                    "enroll --project <project> --task <task> [--display <nickname>] [--login <login>] [--loopback-only]";
                            case "retire" ->
                                    "retire --project <project> --task <task> [--login <login>]";
                            case "clear" -> "clear [--project <project>] [--login <login>]";
                            case "members" ->
                                    "members --project <project> [--login <login>] [--loopback-only]";
                            case "part" ->
                                    "part --project <project> --person <person> [--login <login>] [--loopback-only]";
                            default ->
                                    "join --project <project> --person <person> [--reset] [--token] [--display <nickname>] [--login <login>] [--loopback-only]";
                        });
    }
}
