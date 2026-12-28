package org.fuin.porelo.message.matrix;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Stands before a real homeserver's or gate's Unix socket and passes each request on. The answer to
 * a chosen one is lost after the server gave it, and from then on the server may seem gone.
 */
final class LosingSocket implements AutoCloseable {

    private final Path server;
    private final ServerSocketChannel listener;
    private final List<String> requests = new ArrayList<>();
    private Predicate<String> lost = request -> false;
    private boolean goneAfter;
    private boolean gone;

    LosingSocket(final Path listener, final Path server) throws IOException {
        this.server = server;
        this.listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        this.listener.bind(UnixDomainSocketAddress.of(listener));
        Files.setPosixFilePermissions(listener, PosixFilePermissions.fromString("rw-------"));
        Thread.ofVirtual().start(this::accept);
    }

    /** Loses the next answer to a request {@code chosen}, given as method and path. */
    synchronized void lose(final Predicate<String> chosen) {
        lost = chosen;
        goneAfter = false;
        gone = false;
    }

    /** Loses the answer to the {@code number}th write from now on, and answers nothing after it. */
    synchronized void goneAtWrite(final int number) {
        final int[] left = {number};
        lost = request -> !request.startsWith("GET ") && --left[0] == 0;
        goneAfter = true;
        gone = false;
    }

    /** Passes everything on again, and says whether the server had seemed gone. */
    synchronized boolean back() {
        final boolean was = gone;
        lose(request -> false);
        return was;
    }

    /** Each request that arrived, as method and path, since the last call. */
    synchronized List<String> requests() {
        final List<String> seen = List.copyOf(requests);
        requests.clear();
        return seen;
    }

    private void accept() {
        try {
            while (true) {
                final SocketChannel client = listener.accept();
                Thread.ofVirtual().start(() -> serve(client));
            }
        } catch (final IOException closed) {
            // The test is over.
        }
    }

    private void serve(final SocketChannel accepted) {
        try (SocketChannel client = accepted) {
            final InputStream in = new BufferedInputStream(Channels.newInputStream(client));
            final var head = new ByteArrayOutputStream();
            while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
                final int next = in.read();
                if (next < 0) {
                    return;
                }
                head.write(next);
            }
            int length = 0;
            for (final String line : head.toString(StandardCharsets.ISO_8859_1).split("\r\n")) {
                if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                    length = Integer.parseInt(line.substring(15).strip());
                }
            }
            final byte[] body = in.readNBytes(length);
            final String request =
                    head.toString(StandardCharsets.ISO_8859_1).split(" HTTP/")[0].split("\\?")[0];
            final boolean losing;
            synchronized (this) {
                requests.add(request);
                if (gone) {
                    return;
                }
                losing = lost.test(request);
                if (losing) {
                    gone = goneAfter;
                    lost = goneAfter ? lost : each -> false;
                }
            }
            final OutputStream out =
                    losing ? OutputStream.nullOutputStream() : Channels.newOutputStream(client);
            try (SocketChannel upstream = SocketChannel.open(UnixDomainSocketAddress.of(server))) {
                final OutputStream to = Channels.newOutputStream(upstream);
                to.write(head.toByteArray());
                to.write(body);
                Channels.newInputStream(upstream).transferTo(out);
            }
        } catch (final IOException ended) {
            // Either side went away, which the other sees by its connection's end.
        }
    }

    @Override
    public void close() throws IOException {
        listener.close();
    }
}
