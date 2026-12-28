package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.net.URI;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/** A private Unix socket whose every connection reaches a {@link FakeHomeserver}. */
final class SocketBridge implements AutoCloseable {

    private final ServerSocketChannel socket;

    private final InetSocketAddress homeserver;

    SocketBridge(final Path path, final FakeHomeserver homeserver) throws IOException {
        this.homeserver =
                new InetSocketAddress("127.0.0.1", URI.create(homeserver.url()).getPort());
        socket = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        socket.bind(UnixDomainSocketAddress.of(path));
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        Thread.ofVirtual().start(this::accept);
    }

    private void accept() {
        try {
            while (true) {
                final SocketChannel client = socket.accept();
                final SocketChannel server = SocketChannel.open(homeserver);
                Thread.ofVirtual().start(() -> copy(client, server));
                Thread.ofVirtual().start(() -> copy(server, client));
            }
        } catch (final IOException closed) {
            // The test is over.
        }
    }

    private static void copy(final SocketChannel from, final SocketChannel to) {
        try (from;
                to) {
            Channels.newInputStream(from).transferTo(Channels.newOutputStream(to));
        } catch (final IOException gone) {
            // Either side has ended, which ends the other.
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
