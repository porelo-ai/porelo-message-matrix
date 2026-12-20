package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The installation's feature {@code matrix} as the verbs meet it: behind the gate, a verb holds the
 * feature for its own run, refused while the feature is being taken out, and a verb that makes or
 * removes rooms tells the homeserver's holder, so no room stands while nothing holds.
 */
final class MatrixFeature {

    /**
     * Where a test puts the lock in place of the installation's; outside {@code PORELO_MATRIX_},
     * whose inherited values give way to the secrets on stdin.
     */
    static final String LOCK_VARIABLE = "PORELO_FEATURE_MATRIX_LOCK";

    /**
     * The verbs that reach the homeserver behind the gate, and so hold the feature while they run.
     */
    static final Set<String> GUARDED =
            Set.of(
                    "setup",
                    "enroll",
                    "retire",
                    "join",
                    "part",
                    "clear",
                    "members",
                    "close",
                    "expel",
                    "keep-room",
                    "drop-room",
                    "backup",
                    "restore");

    /** The verbs that can make a room or bring rooms back: the holder holds before they change. */
    static final Set<String> HOLD_FIRST = Set.of("keep-room", "restore");

    /** The verbs after which the holder counts again. */
    static final Set<String> RECOUNT_AFTER = Set.of("keep-room", "drop-room", "restore", "clear");

    /** How long the holder may take to answer one wake, before {@code limits.services}. */
    private static final Duration ANSWER = Duration.ofSeconds(30);

    private MatrixFeature() {}

    /**
     * Whether this account's own homeserver is the one behind the gate. An account that names no
     * configuration directory has none of its own: a client of the gate, which the gate guards for
     * each request.
     */
    private static boolean behindTheGate(final Map<String, String> env) throws Failure {
        final String xdg = env.get("XDG_CONFIG_HOME");
        final String home = env.get("HOME");
        if ((xdg == null || !Path.of(xdg).isAbsolute())
                && (home == null || !Path.of(home).isAbsolute())) {
            return false;
        }
        return Expel.gated(env);
    }

    /** Whether a holder stands beside it: none does for one that keeps its rooms without it. */
    private static boolean held(final Map<String, String> env) throws Failure {
        return behindTheGate(env) && !Expel.adopted(env);
    }

    /** The installation's lock, or the one a test names. */
    static Path lock(final Map<String, String> env) {
        final String given = env.get(LOCK_VARIABLE);
        return given == null || given.isEmpty() ? FeatureLock.MATRIX : Path.of(given);
    }

    /**
     * Holds the feature for {@code verb}'s run when the verb reaches the homeserver behind the
     * gate: 75 while the feature is being taken out, 69 when it is not installed, before anything
     * reaches the homeserver. Null when the verb holds nothing.
     */
    static @Nullable FeatureLock guard(final String verb, final Map<String, String> env)
            throws Failure {
        if (!GUARDED.contains(verb) || !behindTheGate(env)) {
            return null;
        }
        return FeatureLock.share(lock(env));
    }

    /** Before {@code verb} changes anything: the holder holds, or the verb does not start. */
    static void before(final String verb, final Map<String, String> env) throws Failure {
        if (!HOLD_FIRST.contains(verb) || !held(env)) {
            return;
        }
        final JsonNode answer = ask(env, "hold");
        if (!answer.path("held").asBoolean(false)) {
            throw new Failure(
                    Exit.UNAVAILABLE,
                    "the homeserver's holder does not hold matrix ("
                            + answer.path("error").asText("no reason given")
                            + "); nothing was changed");
        }
    }

    /**
     * After {@code verb}: the holder counts again, or for a clear of the whole homeserver, learns
     * that no room is left. A holder that cannot be told keeps the hold it has, which is said.
     */
    static void after(
            final String verb,
            final List<String> args,
            final Map<String, String> env,
            final boolean done,
            final PrintStream err)
            throws Failure {
        if (!RECOUNT_AFTER.contains(verb) || !held(env)) {
            return;
        }
        final boolean whole = "clear".equals(verb) && !args.contains("--project");
        if ("clear".equals(verb) && !whole) {
            return;
        }
        try {
            ask(env, whole && done ? "cleared" : "recount");
        } catch (final Failure failure) {
            if (done) {
                throw new Failure(
                        Exit.UNAVAILABLE,
                        verb
                                + " is done, but the homeserver's holder could not count again: "
                                + failure.getMessage(),
                        failure);
            }
            err.println(Main.NAME + ": " + failure.getMessage());
        }
    }

    /** One wake of the holder on its socket, answered with one JSON line. */
    static JsonNode ask(final Map<String, String> env, final String request) throws Failure {
        final Path socket = Hold.socket(env);
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(socket));
            channel.write(ByteBuffer.wrap((request + "\n").getBytes(StandardCharsets.UTF_8)));
            final Thread watch = closeAfter(channel, Limits.services(ANSWER));
            try {
                final @Nullable String line =
                        new BufferedReader(
                                        new InputStreamReader(
                                                Channels.newInputStream(channel),
                                                StandardCharsets.UTF_8))
                                .readLine();
                if (line == null) {
                    throw new IOException("no answer");
                }
                return MatrixClient.JSON.readTree(line);
            } finally {
                watch.interrupt();
            }
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.UNAVAILABLE,
                    "the homeserver's holder does not answer on " + socket + ": " + ex.getMessage(),
                    ex);
        }
    }

    private static Thread closeAfter(final SocketChannel channel, final Duration limit) {
        return Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                Thread.sleep(limit);
                                channel.close();
                            } catch (final InterruptedException | IOException done) {
                                // Answered in time, or closed already.
                            }
                        });
    }
}
