package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.HomeserverToken.registrationToken;
import static org.fuin.porelo.message.matrix.LogRedactor.diagnosticLine;
import static org.fuin.porelo.message.matrix.LogRedactor.stripControls;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.Observed;

/** Waits for the homeserver to answer and reports a safe startup cause. */
final class ReadinessProbe {

    private ReadinessProbe() {}

    /** The first start pulls the image; measured 5 to 6 s on the test machines. */
    static final Duration START_TIMEOUT = Duration.ofSeconds(180);

    private static final Pattern ERROR_LEVEL = Pattern.compile("(?:^|\\s)ERROR(?:\\s|:|$)");

    private static final Duration DIAGNOSTIC_TIMEOUT = Duration.ofSeconds(4);

    private static final Duration PROBE_INTERVAL = Duration.ofMillis(200);

    /** One probe's connect and answer: a port that takes the connection and never answers. */
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(2);

    static void awaitUp(final URI url, final PrintStream err) throws Failure {
        awaitUp(url, Limits.machines(START_TIMEOUT), err);
    }

    /** Waits after a unit start, protecting any additional secrets made during this invocation. */
    static void awaitUp(
            final URI url,
            final Map<String, String> env,
            final Unit unit,
            final PrintStream err,
            final String... secrets)
            throws Failure {
        awaitUp(url, Limits.machines(START_TIMEOUT), env, unit, err, secrets);
    }

    /** Waits after starting the unit, with its environment available to protect diagnostics. */
    static void awaitUp(
            final URI url,
            final Duration within,
            final Map<String, String> env,
            final Unit unit,
            final PrintStream err,
            final String... secrets)
            throws Failure {
        awaitUp(
                url,
                within,
                env,
                unit,
                Clock.systemUTC(),
                System::nanoTime,
                Progress.INTERVAL,
                err,
                () -> Thread.sleep(Limits.polling(PROBE_INTERVAL)),
                secrets);
    }

    /** Until the homeserver answers on its port, within the limit given. */
    static void awaitUp(final URI url, final Duration within, final PrintStream err)
            throws Failure {
        if (!answersWithin(
                url,
                within,
                Clock.systemUTC(),
                System::nanoTime,
                Progress.INTERVAL,
                err,
                () -> Thread.sleep(Limits.polling(PROBE_INTERVAL)),
                progressSecrets(Map.of()))) {
            throw new Failure(Exit.TEMPORARY, timeout(url, within));
        }
    }

    /** A wait whose deadline clock, elapsed time, and polling pause are injectable. */
    static void awaitUp(
            final URI url,
            final Duration within,
            final Map<String, String> env,
            final Unit unit,
            final Clock clock,
            final LongSupplier nanoTime,
            final Duration interval,
            final PrintStream err,
            final Pause pause,
            final String... secrets)
            throws Failure {
        if (!answersWithin(
                url,
                within,
                clock,
                nanoTime,
                interval,
                err,
                pause,
                progressSecrets(env, secrets))) {
            throw new Failure(
                    Exit.TEMPORARY,
                    timeout(url, within) + "\n" + startupCause(env, unit, List.of(secrets)));
        }
    }

    @FunctionalInterface
    interface Pause {
        void sleep() throws InterruptedException;
    }

    private static List<String> progressSecrets(
            final Map<String, String> env, final String... additional) {
        final List<String> secrets = new ArrayList<>(List.of(additional));
        addEnvironmentSecrets(env, secrets);
        try {
            secrets.add(registrationToken(env));
        } catch (final Failure ex) {
            // Progress carries only the endpoint, never a unit log or command output.
        }
        return secrets;
    }

    private static void addEnvironmentSecrets(
            final Map<String, String> env, final List<String> secrets) {
        env.forEach(
                (key, value) -> {
                    if (key.startsWith("PORELO_MATRIX_")
                            && (key.contains("TOKEN")
                                    || key.contains("PASSWORD")
                                    || key.contains("SECRET"))) {
                        secrets.add(value);
                    }
                });
    }

    private static String timeout(final URI url, final Duration within) {
        return "the homeserver at "
                + Config.shown(url)
                + " did not answer within "
                + within.toSeconds()
                + " s";
    }

    private static boolean answersWithin(
            final URI url,
            final Duration within,
            final Clock clock,
            final LongSupplier nanoTime,
            final Duration interval,
            final PrintStream err,
            final Pause pause,
            final List<String> secrets)
            throws Failure {
        final HttpClient http =
                HttpClient.newBuilder().connectTimeout(Limits.services(PROBE_TIMEOUT)).build();
        final Instant deadline = clock.instant().plus(within);
        final URI asked = url.resolve(MatrixRoutes.VERSIONS.template());
        // The whole wait is one request to the observer: a start is tried hundreds of times.
        try (Observed observed =
                        Http.observe(
                                Observation.observer(),
                                MatrixRoutes.VERSIONS,
                                MatrixClient.reached(url).getHost(),
                                url.getPort());
                Progress progress = new Progress(nanoTime, interval, err, secrets)) {
            progress.phase("waiting for the homeserver on " + url.getRawAuthority(), within);
            while (clock.instant().isBefore(deadline)) {
                progress.tick();
                try {
                    final HttpResponse<Void> response =
                            http.send(
                                    probe(asked, observed), HttpResponse.BodyHandlers.discarding());
                    if (response.statusCode() == 200) {
                        observed.answered(200, response.headers());
                        observed.sent(0);
                        observed.ended(0);
                        return true;
                    }
                } catch (final IOException ex) {
                    // Not listening yet.
                } catch (final InterruptedException ex) {
                    observed.failed("interrupted");
                    Thread.currentThread().interrupt();
                    throw new Failure(
                            Exit.TEMPORARY, "interrupted while waiting for the homeserver", ex);
                }
                try {
                    pause.sleep();
                } catch (final InterruptedException ex) {
                    observed.failed("interrupted");
                    Thread.currentThread().interrupt();
                    throw new Failure(
                            Exit.TEMPORARY, "interrupted while waiting for the homeserver", ex);
                }
            }
            progress.timeout();
            observed.failed("timeout");
            return false;
        }
    }

    /**
     * One try. A port that takes the connection and never answers holds no request past its limit,
     * so the wait's own is kept.
     */
    private static HttpRequest probe(final URI asked, final Observed observed) {
        return SocketWire.traced(
                HttpRequest.newBuilder(asked).timeout(Limits.services(PROBE_TIMEOUT)).build(),
                observed.headers());
    }

    private static String startupCause(
            final Map<String, String> env, final Unit unit, final List<String> additionalSecrets) {
        final FutureTask<String> cause =
                new FutureTask<>(() -> readStartupCause(env, unit, additionalSecrets));
        Thread.ofPlatform().daemon().name("homeserver-startup-cause").start(cause);
        try {
            return cause.get(Limits.machines(DIAGNOSTIC_TIMEOUT).toNanos(), TimeUnit.NANOSECONDS);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "the homeserver's unit is unknown";
        } catch (final ExecutionException | TimeoutException ex) {
            return "the homeserver's unit is unknown";
        } finally {
            cause.cancel(true);
        }
    }

    private static String readStartupCause(
            final Map<String, String> env, final Unit unit, final List<String> additionalSecrets) {
        final List<String> secrets = new ArrayList<>(additionalSecrets);
        try {
            secrets.add(registrationToken(env));
        } catch (final Failure ex) {
            // Without the local token, no log line can be proved safe to print.
            return "the homeserver's unit is " + unit.state();
        }
        addEnvironmentSecrets(env, secrets);
        final List<String> log =
                unit.recentLog().stream()
                        .filter(line -> line.length() <= PodmanUnit.MESSAGE_LIMIT)
                        .toList();
        final Optional<String> summary =
                log.reversed().stream()
                        .filter(line -> stripControls(line).startsWith("Error: "))
                        .findFirst();
        final Optional<String> chosen =
                summary.or(
                        () ->
                                log.reversed().stream()
                                        .filter(
                                                line ->
                                                        ERROR_LEVEL
                                                                .matcher(stripControls(line))
                                                                .find())
                                        .findFirst());
        if (chosen.isEmpty()) {
            return "the homeserver's unit is "
                    + unit.state()
                    + unit.unreadableLog()
                            .map(why -> "; its log could not be read: " + why)
                            .orElse("");
        }
        final String raw = chosen.orElseThrow();
        return diagnosticLine(raw, secrets);
    }
}
