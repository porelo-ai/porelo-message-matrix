package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.net.StandardProtocolFamily;
import java.net.URI;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import jdk.net.ExtendedSocketOptions;
import org.jspecify.annotations.Nullable;

/** Only the homeserver account's private socket may receive the gate's credentials. */
final class GateHomeserver implements GateService.Backend {
    /** How much of a refusal passed on is read for its errcode. */
    private static final int KEPT = 65536;

    private final Map<String, String> env;

    GateHomeserver(final Map<String, String> env) {
        this.env = env;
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

    @Override
    public GateResponse passwordLogin(final GateRequest request) throws IOException, Failure {
        try (SocketChannel upstream = connect()) {
            request.forward(Channels.newOutputStream(upstream));
            final Wire.Reply reply =
                    SocketWire.read(
                            new BufferedInputStream(Channels.newInputStream(upstream)),
                            request.method());
            return GateResponse.upstream(reply, Refusal.of(reply, request.secrets()));
        }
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

    private SocketChannel connect() throws IOException, Failure {
        final SocketChannel upstream = SocketChannel.open(StandardProtocolFamily.UNIX);
        try {
            upstream.connect(UnixDomainSocketAddress.of(socket()));
            final var owner = MatrixClient.runningAccount();
            if (!upstream.getOption(ExtendedSocketOptions.SO_PEERCRED).user().equals(owner)) {
                throw new IOException("Unix listener is not owned by the homeserver account");
            }
            return upstream;
        } catch (final IOException | Failure | RuntimeException ex) {
            upstream.close();
            throw ex;
        }
    }

    @Override
    public GateService.Passed forward(final GateRequest request, final OutputStream out)
            throws IOException, Failure {
        try (SocketChannel upstream = connect()) {
            request.forward(Channels.newOutputStream(upstream));
            final var in = new BufferedInputStream(Channels.newInputStream(upstream));
            final String line = GateRequest.requiredLine(in);
            if (!line.matches("HTTP/1\\.[01] [1-5][0-9]{2}.*")) {
                throw new IOException("homeserver answered an invalid status line");
            }
            final int status = Integer.parseInt(line.substring(9, 12));
            out.write((line + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            // No whole-request deadline: a sync may remain held open for its requested timeout.
            if (status < 400) {
                in.transferTo(out);
                out.flush();
                return new GateService.Passed(status, "");
            }
            final var kept = new ByteArrayOutputStream();
            final byte[] buffer = new byte[8192];
            for (int count = in.read(buffer); count >= 0; count = in.read(buffer)) {
                out.write(buffer, 0, count);
                kept.write(buffer, 0, Math.min(count, KEPT - kept.size()));
            }
            out.flush();
            return new GateService.Passed(status, errcode(line, kept.toByteArray(), request));
        }
    }
}
