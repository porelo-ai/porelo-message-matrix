package org.fuin.porelo.message.matrix;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** A lifecycle verb's options, read from its arguments and checked into the verb's own request. */
final class LifecycleOptions {

    /** A project, task or local person name, as part of a Matrix id. */
    static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._=-]{0,120}");

    /**
     * A display name: a nickname a person gives a task, what enroll --display and a person's name
     * on keep-room's input allow.
     */
    static final Pattern DISPLAY = Pattern.compile("[^\\p{Cc}\\p{Cf}@:]{1,64}");

    private LifecycleOptions() {}

    static Lifecycle.Request request(final String verb, final List<String> args) throws Failure {
        String project = null;
        String task = null;
        String person = null;
        boolean reset = false;
        boolean token = false;
        boolean loopbackOnly = false;
        String display = null;
        String login = null;
        String conversation = null;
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
                case "--conversation" -> {
                    if ("clear".equals(verb) || !Conversation.named(value)) {
                        throw usage(verb);
                    }
                    conversation = value;
                }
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
                    case "close" -> task == null && person == null && conversation != null;
                    default -> false;
                };
        if (project == null || !ok) {
            throw usage(verb);
        }
        if (conversation != null) {
            final Conversation within = new Conversation(project, conversation);
            // A person signs in through the gate with their own login: no password, token or name
            // is given to them here.
            if (reset || token || "join".equals(verb) && display != null) {
                throw new Failure(
                        Exit.USAGE,
                        "join --conversation takes no --reset, --token or --display: a person signs"
                                + " in with their own login on this machine");
            }
            return inConversation(verb, within, task, person, display, login, loopbackOnly);
        }
        // The check above holds a task or a person for each verb that needs one.
        return switch (verb) {
            case "setup" -> new SetupService.Request(project, login, loopbackOnly);
            case "enroll" ->
                    new EnrollService.Request(
                            project, Objects.requireNonNull(task), display, login, loopbackOnly);
            case "retire" ->
                    new RetireService.Request(project, Objects.requireNonNull(task), login);
            case "join" ->
                    new JoinService.Request(
                            project,
                            Objects.requireNonNull(person),
                            reset,
                            token,
                            display,
                            login,
                            loopbackOnly);
            case "part" ->
                    new PartService.Request(
                            project, Objects.requireNonNull(person), login, loopbackOnly);
            case "clear" -> new ClearService.Request(project, login);
            case "members" -> new MembersService.Request(project, login, loopbackOnly);
            default -> throw usage(verb);
        };
    }

    private static Lifecycle.Request inConversation(
            final String verb,
            final Conversation within,
            final @Nullable String task,
            final @Nullable String person,
            final @Nullable String display,
            final @Nullable String login,
            final boolean loopbackOnly)
            throws Failure {
        return switch (verb) {
            case "setup" -> new ConversationService.Setup(within, login, loopbackOnly);
            case "enroll" ->
                    new ConversationService.Enroll(
                            within, Objects.requireNonNull(task), display, login, loopbackOnly);
            case "retire" ->
                    new ConversationService.Retire(within, Objects.requireNonNull(task), login);
            case "join" ->
                    new ConversationService.Join(
                            within, Objects.requireNonNull(person), login, loopbackOnly);
            case "part" ->
                    new ConversationService.Part(
                            within, Objects.requireNonNull(person), login, loopbackOnly);
            case "members" -> new ConversationService.MembersOf(within, login, loopbackOnly);
            case "close" -> new ConversationService.Close(within, login, loopbackOnly);
            default -> throw usage(verb);
        };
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

    static Failure usage(final String verb) {
        return new Failure(
                Exit.USAGE,
                "usage: "
                        + switch (verb) {
                            case "setup" ->
                                    "setup --project <project> [--conversation <name>] [--login <login>] [--loopback-only]";
                            case "enroll" ->
                                    "enroll --project <project> [--conversation <name>] --task <task> [--display <nickname>] [--login <login>] [--loopback-only]";
                            case "retire" ->
                                    "retire --project <project> [--conversation <name>] --task <task> [--login <login>]";
                            case "close" ->
                                    "close --project <project> --conversation <name> [--login <login>] [--loopback-only]";
                            case "clear" -> "clear [--project <project>] [--login <login>]";
                            case "members" ->
                                    "members --project <project> [--conversation <name>] [--login <login>] [--loopback-only]";
                            case "part" ->
                                    "part --project <project> [--conversation <name>] --person <person> [--login <login>] [--loopback-only]";
                            default ->
                                    "join --project <project> [--conversation <name>] --person <person> [--reset] [--token] [--display <nickname>] [--login <login>] [--loopback-only]";
                        });
    }
}
