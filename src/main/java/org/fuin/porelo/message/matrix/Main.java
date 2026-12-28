package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.wire.LimitFactors;

/** The transport's entry point, called by Porelo with a verb and its arguments. */
public final class Main {

    static final String NAME = "porelo-message-transport-matrix";

    /** The verbs Porelo hands its secrets or a project's settings, on stdin. */
    private static final Set<String> TAKES_INPUT =
            Set.of(
                    "check",
                    "send",
                    "poll",
                    "receipt",
                    "read",
                    "rename",
                    "settings",
                    "setup",
                    "enroll",
                    "retire",
                    "join",
                    "part",
                    "clear",
                    "members",
                    "close",
                    "expel");

    private Main() {}

    public static void main(final String[] args) {
        // First, before any token is read: no other process of the account reads them from the
        // running transport.
        try {
            Hardening.notDumpable();
        } catch (final IllegalStateException ex) {
            System.err.println(NAME + ": " + ex.getMessage());
            System.exit(Exit.CONFIG);
        }
        System.exit(
                run(
                        args,
                        System.getenv(),
                        isTerminal(Path.of("/proc/self/fd/0"))
                                ? InputStream.nullInputStream()
                                : System.in,
                        System.out,
                        System.err,
                        VerbTelemetry.Opener.PROCESS));
    }

    /**
     * Runs one invocation and answers its exit code, so a test can call it without ending the JVM.
     */
    static int run(
            final String[] args,
            final Map<String, String> env,
            final PrintStream out,
            final PrintStream err) {
        return run(args, env, InputStream.nullInputStream(), out, err);
    }

    /**
     * With stdin, on which Porelo hands the secrets it kept and a project's settings; the
     * environment is read for them only when it hands none there.
     */
    static int run(
            final String[] args,
            final Map<String, String> given,
            final InputStream stdin,
            final PrintStream out,
            final PrintStream err) {
        return run(args, given, stdin, out, err, VerbTelemetry.Opener.OFF);
    }

    /** With what opens the run's telemetry; without one, nothing is recorded and nobody asked. */
    static int run(
            final String[] args,
            final Map<String, String> given,
            final InputStream stdin,
            final PrintStream out,
            final PrintStream err,
            final VerbTelemetry.Opener opener) {
        final String[] verbArgs;
        Limits.use(LimitFactors.DEFAULT);
        if (args.length > 0 && LimitFactors.OPTION.equals(args[0])) {
            if (args.length < 2) {
                err.println(NAME + ": " + LimitFactors.OPTION + ": the limits line is missing");
                return Exit.USAGE;
            }
            try {
                Limits.use(LimitFactors.parse(args[1]));
            } catch (final IllegalArgumentException ex) {
                err.println(NAME + ": " + LimitFactors.OPTION + ": " + ex.getMessage());
                return Exit.USAGE;
            }
            verbArgs = Arrays.copyOfRange(args, 2, args.length);
        } else {
            verbArgs = args;
        }
        return runVerb(verbArgs, given, stdin, out, err, opener);
    }

    private static int runVerb(
            final String[] args,
            final Map<String, String> given,
            final InputStream stdin,
            final PrintStream out,
            final PrintStream err,
            final VerbTelemetry.Opener opener) {
        // Fail closed: an unknown verb stops with an exit code rather than being guessed at.
        if (args.length == 0) {
            err.println(
                    "usage: " + NAME + " [" + LimitFactors.OPTION + " <line>] <verb> [arguments]");
            return Exit.USAGE;
        }
        final List<String> rest = Arrays.asList(args).subList(1, args.length);
        try {
            final Map<String, String> env;
            final InputStream in;
            if (TAKES_INPUT.contains(args[0])) {
                final Input input = input(args[0], stdin, given);
                env = input.env();
                in = input.settings();
            } else {
                env = given;
                in = InputStream.nullInputStream();
            }
            try (VerbTelemetry telemetry =
                    VerbTelemetry.open(opener, args[0], rest, given, env, err)) {
                final int exitCode = perform(args[0], rest, env, in, out, err);
                telemetry.ended(exitCode);
                return exitCode;
            }
        } catch (final Failure failure) {
            return reportFailure(args[0], failure, err);
        }
    }

    private static int perform(
            final String verb,
            final List<String> rest,
            final Map<String, String> env,
            final InputStream in,
            final PrintStream out,
            final PrintStream err) {
        final String prefix = NAME + " " + verb + ": ";
        // Porelo reports a poll that ends well with anything on stderr as a failure, so its lines
        // wait for its end.
        final List<String> failedTries = Collections.synchronizedList(new ArrayList<>());
        FailedTries.use(
                "poll".equals(verb)
                        ? line -> failedTries.add(prefix + line)
                        : line -> err.println(prefix + line));
        try {
            try (FeatureLock held = MatrixFeature.guard(verb, env)) {
                MatrixFeature.before(verb, env);
                boolean done = false;
                try {
                    switch (verb) {
                        case "describe" -> Describe.run(rest, out);
                        case "check" -> Check.run(rest, env);
                        case "send" -> Send.run(rest, Config.from(env), out);
                        case "poll" -> Poll.run(rest, Config.from(env), env, err);
                        case "receipt" -> Receipt.run(rest, Config.from(env), env, out, err);
                        case "read" -> Read.run(rest, Config.from(env), env);
                        case "rename" -> Rename.run(rest, Config.from(env));
                        case "room" -> Room.start(rest, env, out, err);
                        case "homeserver-token" -> HomeserverToken.run(rest, env);
                        case "gate" -> Gate.run(rest, env, out, err);
                        case "hold" -> Hold.run(rest, env, out, err);
                        case "settings" -> SettingsCheck.run(rest, in, out);
                        case "setup",
                                "enroll",
                                "retire",
                                "join",
                                "part",
                                "clear",
                                "members",
                                "close" ->
                                Lifecycle.run(verb, rest, env, in, out);
                        case "expel" -> Expel.run(rest, env, out, new PodmanUnit(env), err);
                        case "backup", "restore" ->
                                Keep.run(verb, rest, env, new PodmanUnit(env), out, err);
                        default -> {
                            err.println(NAME + ": unknown verb '" + verb + "'");
                            return Exit.USAGE;
                        }
                    }
                    done = true;
                } finally {
                    MatrixFeature.after(verb, env, done, err);
                }
            }
            return Exit.OK;
        } catch (final Failure failure) {
            failedTries.forEach(err::println);
            return reportFailure(verb, failure, err);
        }
    }

    private static Input input(
            final String verb, final InputStream stdin, final Map<String, String> given)
            throws Failure {
        try {
            return Input.resolve(stdin, given);
        } catch (final Failure failure) {
            // check knows two answers, usable or not.
            if ("check".equals(verb)) {
                throw new Failure(
                        CheckService.NOT_USABLE,
                        failure.getMessage() == null ? "not usable" : failure.getMessage(),
                        failure);
            }
            throw failure;
        }
    }

    /**
     * Whether stdin is a terminal, where a person runs a verb by hand with the environment of the
     * old way: read there, the verb would wait for an end of input that never comes. Porelo hands a
     * pipe or a file, never a terminal.
     */
    static boolean isTerminal(final Path stdin) {
        try {
            final String target = Files.readSymbolicLink(stdin).toString();
            return target.startsWith("/dev/pts/") || target.startsWith("/dev/tty");
        } catch (final IOException | UnsupportedOperationException ex) {
            return false;
        }
    }

    /** The failure on stderr as a run ends with it, so a test reads the very lines Porelo reads. */
    static int reportFailure(final String verb, final Failure failure, final PrintStream err) {
        err.println(NAME + " " + verb + ": " + failure.getMessage());
        return failure.exitCode();
    }
}
