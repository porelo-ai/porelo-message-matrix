package org.fuin.porelo.message.matrix;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import jdk.net.ExtendedSocketOptions;
import org.jspecify.annotations.Nullable;

/**
 * The host's per-connection Matrix gate, with no caller-selected administrative operation: it reads
 * each request from the connection, hands it to the {@link GateService} and writes the answer.
 */
final class Gate {

    private final String login;
    private final PrintStream err;
    private final GateService service;
    private final Path feature;

    Gate(
            final String login,
            final Map<String, String> env,
            final Path group,
            final GateService.Backend backend,
            final PrintStream err)
            throws Failure {
        this.login = login;
        this.err = err;
        this.feature = MatrixFeature.lock(env);
        final Path home = HomeserverConf.directory(env);
        service =
                new GateService(
                        login,
                        home,
                        group,
                        backend,
                        new GateLoginTokens(
                                home.resolve("gate").resolve("login-tokens"), Clock.systemUTC()));
    }

    static void run(
            final List<String> args,
            final Map<String, String> env,
            final PrintStream out,
            final PrintStream err)
            throws Failure {
        if (args.equals(List.of("--prepare"))) {
            GatePreparation.run(env, out, err);
            return;
        }
        if (!args.isEmpty()) {
            throw new Failure(Exit.USAGE, "usage: gate [--prepare]");
        }
        try {
            final var inherited = System.inheritedChannel();
            if (!(inherited instanceof SocketChannel socket)
                    || !socket.isConnected()
                    || !(socket.getRemoteAddress() instanceof UnixDomainSocketAddress)) {
                throw new Failure(Exit.CONFIG, "gate requires a connected inherited Unix socket");
            }
            try (socket) {
                final String caller =
                        socket.getOption(ExtendedSocketOptions.SO_PEERCRED).user().getName();
                new Gate(
                                caller,
                                env,
                                Path.of(
                                        env.getOrDefault(
                                                "PORELO_MATRIX_GATE_GROUP_FILE", "/etc/group")),
                                new GateHomeserver(env),
                                err)
                        .serve(
                                new BufferedInputStream(Channels.newInputStream(socket)),
                                Channels.newOutputStream(socket),
                                socket);
            }
        } catch (final IOException | UnsupportedOperationException ex) {
            throw new Failure(Exit.CONFIG, "gate cannot use its inherited Unix socket", ex);
        }
    }

    void serve(final InputStream in, final OutputStream out) throws IOException {
        serve(in, out, null);
    }

    /**
     * With {@code connection} closed when a request does not arrive whole in {@link #IDLE}: a
     * connection held open, by a caller long since out of the group too, holds a process and one of
     * the socket's connections.
     */
    void serve(final InputStream in, final OutputStream out, final @Nullable Closeable connection)
            throws IOException {
        serve(in, out, connection, Limits.services(IDLE));
    }

    /** As with {@link #IDLE}, under a limit of the caller's. */
    void serve(
            final InputStream in,
            final OutputStream out,
            final @Nullable Closeable connection,
            final java.time.Duration limit)
            throws IOException {
        for (; ; ) {
            final GateRequest request;
            final AtomicBoolean idled = new AtomicBoolean();
            final @Nullable Thread watch =
                    connection == null ? null : idle(connection, limit, idled);
            try {
                request = GateRequest.read(in);
            } catch (final IOException ex) {
                if (idled.get()) {
                    // Closed for idling: nobody is there to answer.
                    return;
                }
                GateResponse.error(400, "M_BAD_JSON").write(out, true);
                refused("-", "-", 400, "");
                return;
            } finally {
                if (watch != null) {
                    watch.interrupt();
                }
            }
            if (request == null) {
                return;
            }
            final String origin =
                    GateRules.originAllowed(request.origin(), request.host())
                            ? request.origin()
                            : "";
            final int status;
            final String reason;
            // Each request holds the installation's feature while it is answered, so a removal
            // never takes the homeserver from under one; refused before anything reaches it.
            final FeatureLock held;
            try {
                held = FeatureLock.share(feature);
            } catch (final Failure failure) {
                err.println(Main.NAME + ": gate: " + failure.getMessage());
                GateResponse.error(503, "M_UNAVAILABLE").write(out, true, origin);
                refused(request.method(), request.path(), 503, "");
                return;
            }
            try (held) {
                switch (service.answer(request(request))) {
                    case GateService.Answer.Forwarded forwarded -> {
                        // The homeserver's answer is copied as it came, framed for a connection
                        // that ends with it, so this one ends with it too.
                        final GateService.Passed passed = forwarded.copy().to(out);
                        if (passed.status() >= 400) {
                            refused(
                                    request.method(),
                                    request.path(),
                                    passed.status(),
                                    passed.errcode());
                        }
                        return;
                    }
                    case GateService.Answer.Own own -> {
                        status = own.response().status();
                        reason = own.response().reason();
                        own.response().write(out, request.close() || status == 400, origin);
                    }
                }
            } catch (final GateService.BrokenOff ex) {
                // Nothing more is written: it would read as the rest of the homeserver's answer.
                refused(
                        request.method(),
                        request.path(),
                        ex.status(),
                        Refusal.clean(String.valueOf(ex.getMessage()), request.secrets()));
                return;
            } catch (final Failure | IOException ex) {
                GateResponse.error(502, "M_UNKNOWN").write(out, true, origin);
                refused(
                        request.method(),
                        request.path(),
                        502,
                        Refusal.clean(
                                ex.getMessage() == null
                                        ? ex.getClass().getSimpleName()
                                        : ex.getMessage(),
                                request.secrets()));
                return;
            }
            if (status >= 400) {
                refused(request.method(), request.path(), status, reason);
            }
            if (request.close() || status == 400) {
                return;
            }
        }
    }

    /** The request as the service decides on it, with the request itself to forward. */
    static GateService.Request request(final GateRequest request) {
        return GateService.Request.of(request);
    }

    /** How long a request may take to arrive whole, a client's pause between two included. */
    static final java.time.Duration IDLE = java.time.Duration.ofMinutes(2);

    /** A thread that closes {@code connection} after {@code limit}, unless interrupted first. */
    private static Thread idle(
            final Closeable connection, final java.time.Duration limit, final AtomicBoolean idled) {
        return Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                Thread.sleep(limit);
                            } catch (final InterruptedException ex) {
                                return;
                            }
                            idled.set(true);
                            try {
                                connection.close();
                            } catch (final IOException ex) {
                                // Closed already.
                            }
                        });
    }

    /** {@code reason} follows the status, where the line's columns end. */
    private void refused(
            final String method, final String path, final int status, final String reason) {
        final String safeLogin = login.matches("[a-zA-Z0-9_-]{1,64}") ? login : "invalid-login";
        // The target query and every body are deliberately absent, including parser diagnostics;
        // a decoded space or other character could not shift the columns of the line.
        final StringBuilder safePath = new StringBuilder();
        path.codePoints().forEach(c -> safePath.appendCodePoint(c <= 32 || c >= 127 ? '?' : c));
        err.println(
                safeLogin
                        + " "
                        + method
                        + " "
                        + safePath
                        + " "
                        + status
                        + (reason.isEmpty() ? "" : " " + reason));
    }
}
