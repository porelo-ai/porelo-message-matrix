package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;

/**
 * What one verb records: a span named by the verb, in the trace of the Porelo that started it, over
 * its requests to the homeserver. Only fixed words and numbers stand on it, never an argument.
 */
final class VerbTelemetry implements AutoCloseable {

    static final String SERVICE = "porelo-transport-matrix";

    static final String COMMAND = "porelo.command";

    static final String EXIT_CODE = "process.exit.code";

    /** What stands for a verb the transport does not know, whose name is the caller's text. */
    static final String UNKNOWN = "unknown";

    /** Every verb that records. */
    static final Set<String> VERBS =
            Set.of(
                    "check",
                    "send",
                    "poll",
                    "receipt",
                    "read",
                    "rename",
                    "room",
                    "homeserver-token",
                    "setup",
                    "enroll",
                    "retire",
                    "join",
                    "part",
                    "clear",
                    "members",
                    "close",
                    "expel",
                    "backup",
                    "restore");

    /**
     * The verbs that record nothing: two send nothing, and the gate and its holder would tell
     * whoever reads the host's telemetry when a person's client asks for what.
     */
    static final Set<String> SILENT = Set.of("describe", "settings", "gate", "hold");

    /** The verbs that answer 78 at once without a homeserver and a token, as every poll may. */
    private static final Set<String> CONFIGURED =
            Set.of("check", "send", "poll", "receipt", "read", "rename");

    private final Telemetry telemetry;

    private final Span span;

    private boolean told;

    private VerbTelemetry(final Telemetry telemetry, final String verb) {
        this.telemetry = telemetry;
        this.span = telemetry.span(verb).start().put(COMMAND, verb);
    }

    /** Opens telemetry for one run, so a test can give its own. */
    @FunctionalInterface
    interface Opener {

        /** The library's, which looks for a collector. */
        Opener PROCESS = Telemetry::process;

        /** Records nothing and asks nobody. */
        Opener OFF = (service, version, given, err) -> Telemetry.off();

        Telemetry open(String service, String version, Map<String, String> given, PrintStream err);
    }

    /**
     * Opens what {@code verb} records, if it records anything.
     *
     * @param given the environment the process was given, never one that secrets were read into
     * @param env the verb's configuration, which decides whether it gets as far as a request
     */
    static VerbTelemetry open(
            final Opener opener,
            final String verb,
            final List<String> arguments,
            final Map<String, String> given,
            final Map<String, String> env,
            final PrintStream err) {
        final boolean records = records(verb, arguments, env);
        final Telemetry telemetry =
                records ? opener.open(SERVICE, version(), given, err) : Telemetry.off();
        final VerbTelemetry opened =
                new VerbTelemetry(telemetry, VERBS.contains(verb) ? verb : UNKNOWN);
        if (records) {
            Observation.use(telemetry.observer());
        }
        return opened;
    }

    private static boolean records(
            final String verb, final List<String> arguments, final Map<String, String> env) {
        if (SILENT.contains(verb)) {
            return false;
        }
        // It asks again until a line comes and is ended by a signal, so its span would never go
        // out.
        if ("room".equals(verb) && !arguments.isEmpty() && "wait".equals(arguments.getFirst())) {
            return false;
        }
        if (!CONFIGURED.contains(verb)) {
            return true;
        }
        try {
            Config.from(env);
            return true;
        } catch (final Failure ex) {
            // The verb says so itself.
            return false;
        }
    }

    /** Tells how the verb ended; a failure by the fixed word of its exit code. */
    void ended(final int exitCode) {
        told = true;
        span.put(EXIT_CODE, exitCode);
        if (exitCode != Exit.OK) {
            span.failed(word(exitCode));
        }
    }

    private static String word(final int exitCode) {
        return switch (exitCode) {
            case Exit.USAGE -> "usage";
            case Exit.DATA -> "data";
            case Exit.UNAVAILABLE -> "unavailable";
            case Exit.TEMPORARY -> "temporary";
            case Exit.PROTOCOL -> "protocol";
            case Exit.NOT_PERMITTED -> "not_permitted";
            case Exit.CONFIG -> "config";
            case CheckService.NOT_USABLE -> "not_usable";
            default -> "failed";
        };
    }

    /** The span first, so the bounded end of the library sends it. */
    @Override
    public void close() {
        Observation.use(HttpObserver.NONE);
        if (!told) {
            span.failed("unexpected");
        }
        span.close();
        telemetry.close();
    }

    /** This build's version, which the build writes into the resource. */
    static String version() {
        try (InputStream in =
                Objects.requireNonNull(
                        VerbTelemetry.class.getResourceAsStream("version"), "version")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
