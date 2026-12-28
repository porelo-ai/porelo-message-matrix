package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Only the homeserver account's private socket may receive the gate's credentials. */
final class GateHomeserver implements GateService.Backend {
    /** How much of a refusal passed on is read for its errcode. */
    private static final int KEPT = 65536;

    /** More than any homeserver holds a sync open. */
    private static final Duration LONGEST_HELD = Duration.ofMinutes(5);

    private final Map<String, String> env;

    private final Duration connectLimit;
    private final Duration requestLimit;

    GateHomeserver(final Map<String, String> env) {
        this(env, MatrixClient.connectTimeout(), MatrixClient.requestTimeout());
    }

    /** With limits of a test's own. */
    GateHomeserver(
            final Map<String, String> env,
            final Duration connectLimit,
            final Duration requestLimit) {
        this.env = env;
        this.connectLimit = connectLimit;
        this.requestLimit = requestLimit;
    }

    @Override
    public void hold() throws Failure {
        MatrixFeature.hold(env);
    }

    @Override
    public MatrixClient client(final String token) throws Failure, IOException {
        final var owner = MatrixClient.runningAccount();
        return new MatrixClient(
                new Config(URI.create("unix:" + socket().toUri().getRawPath()), token),
                Listener.TABLES,
                owner);
    }

    @Override
    public GateResponse exchange(final String token, final Ask ask, final @Nullable JsonNode body)
            throws Failure, IOException {
        final MatrixClient client = client(token);
        final Wire.Reply reply = client.rawExchange(ask, body);
        return GateResponse.upstream(reply, client.refusal(reply, body));
    }

    /** One deadline over all of it, as for a request of the transport's own. */
    @Override
    public GateResponse passwordLogin(final GateRequest request) throws IOException, Failure {
        try (TimedSocket upstream = connect()) {
            upstream.write(wire(request));
            final Wire.Reply reply =
                    SocketWire.read(new BufferedInputStream(upstream.input()), request.method());
            return GateResponse.upstream(reply, Refusal.of(reply, request.secrets()));
        }
    }

    private static byte[] wire(final GateRequest request) throws IOException {
        final var bytes = new ByteArrayOutputStream();
        request.forward(bytes);
        return bytes.toByteArray();
    }

    /**
     * The homeserver's private socket, or why there is none to use, in words for the gate's log.
     */
    private Path socket() throws IOException, Failure {
        try {
            return GateFiles.socket(env);
        } catch (final NoSuchFileException ex) {
            throw new IOException("the homeserver's socket is not there: is it running?", ex);
        }
    }

    private TimedSocket connect() throws IOException, Failure {
        final var owner = MatrixClient.runningAccount();
        final TimedSocket upstream = TimedSocket.open(socket(), connectLimit, requestLimit);
        try {
            if (!upstream.peer().equals(owner)) {
                throw new IOException("Unix listener is not owned by the homeserver account");
            }
            return upstream;
        } catch (final IOException | RuntimeException ex) {
            upstream.close();
            throw ex;
        }
    }

    /**
     * No deadline over all of it: a sync is held open for as long as the client asks, and a large
     * answer takes its time. Each step has one, so a homeserver that says nothing ends it.
     */
    @Override
    public GateService.Passed forward(final GateRequest request, final OutputStream out)
            throws IOException, Failure {
        try (TimedSocket upstream = connect()) {
            upstream.write(wire(request));
            upstream.within(requestLimit.plus(held(request)));
            final var in = new BufferedInputStream(upstream.input());
            final String line = GateRequest.requiredLine(in);
            if (!line.matches("HTTP/1\\.[01] [1-5][0-9]{2}.*")) {
                throw new IOException("homeserver answered an invalid status line");
            }
            final int status = Integer.parseInt(line.substring(9, 12));
            try {
                return pass(request, upstream, in, out, line, status);
            } catch (final IOException ex) {
                throw new GateService.BrokenOff(status, ex);
            }
        }
    }

    private GateService.Passed pass(
            final GateRequest request,
            final TimedSocket upstream,
            final InputStream in,
            final OutputStream out,
            final String line,
            final int status)
            throws IOException {
        out.write((line + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        final var kept = new ByteArrayOutputStream();
        final byte[] buffer = new byte[8192];
        while (true) {
            // Counted anew for each read: how long the client takes to read is not the
            // homeserver's.
            upstream.within(requestLimit);
            final int count = in.read(buffer);
            if (count < 0) {
                break;
            }
            out.write(buffer, 0, count);
            if (status >= 400) {
                kept.write(buffer, 0, Math.min(count, KEPT - kept.size()));
            }
        }
        out.flush();
        return new GateService.Passed(
                status, status < 400 ? "" : errcode(line, kept.toByteArray(), request));
    }

    /** How long the client asks the homeserver to hold its answer back, within reason. */
    private static Duration held(final GateRequest request) {
        // The sliding sync is a POST; /events is the older form.
        if (!request.path().endsWith("/sync") && !request.path().endsWith("/events")) {
            return Duration.ZERO;
        }
        final String millis = request.parameter("timeout");
        if (!millis.matches("[0-9]{1,18}")) {
            return Duration.ZERO;
        }
        final Duration asked = Duration.ofMillis(Long.parseLong(millis));
        return asked.compareTo(LONGEST_HELD) < 0 ? asked : LONGEST_HELD;
    }

    /** A refusal cut short here, or framed as no HTTP answer is, was passed on and names none. */
    private static String errcode(final String line, final byte[] rest, final GateRequest request) {
        final byte[] head = (line + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
        try {
            final String errcode =
                    Refusal.errcode(
                            SocketWire.read(
                                            new SequenceInputStream(
                                                    new ByteArrayInputStream(head),
                                                    new ByteArrayInputStream(rest)),
                                            request.method())
                                    .body());
            // An echoed secret is none.
            return Refusal.clean(errcode, request.secrets()).equals(errcode) ? errcode : "";
        } catch (final IOException ex) {
            return "";
        }
    }
}
