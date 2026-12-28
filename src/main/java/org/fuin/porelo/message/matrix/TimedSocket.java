package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import jdk.net.ExtendedSocketOptions;

/**
 * A connection on a Unix socket whose every read and write ends at a deadline, so a listener that
 * accepts and says nothing holds nobody. The deadline may be moved between two of them.
 */
final class TimedSocket implements AutoCloseable {

    private final SocketChannel channel;
    private final Selector selector;
    private final SelectionKey key;
    private long deadline;

    private TimedSocket(final SocketChannel channel, final Selector selector, final long deadline)
            throws IOException {
        this.channel = channel;
        this.selector = selector;
        this.deadline = deadline;
        channel.configureBlocking(false);
        this.key = channel.register(selector, SelectionKey.OP_CONNECT);
    }

    /** Connected within {@code connect} and {@code whole}, which holds until it is moved. */
    static TimedSocket open(final Path path, final Duration connect, final Duration whole)
            throws IOException {
        final long deadline = System.nanoTime() + whole.toNanos();
        final SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX);
        try {
            final Selector selector = Selector.open();
            try {
                final TimedSocket socket = new TimedSocket(channel, selector, deadline);
                socket.connect(path, connect);
                return socket;
            } catch (final IOException | RuntimeException ex) {
                selector.close();
                throw ex;
            }
        } catch (final IOException | RuntimeException ex) {
            channel.close();
            throw ex;
        }
    }

    /** Ends every read and write from now on {@code limit} from now. */
    void within(final Duration limit) {
        deadline = System.nanoTime() + limit.toNanos();
    }

    /** Who listens. */
    UserPrincipal peer() throws IOException {
        return channel.getOption(ExtendedSocketOptions.SO_PEERCRED).user();
    }

    private void connect(final Path path, final Duration connect) throws IOException {
        if (!channel.connect(UnixDomainSocketAddress.of(path))) {
            final long own = System.nanoTime() + connect.toNanos();
            while (!channel.finishConnect()) {
                await(SelectionKey.OP_CONNECT, own - deadline < 0 ? own : deadline);
            }
        }
    }

    void write(final byte[] bytes) throws IOException {
        final ByteBuffer left = ByteBuffer.wrap(bytes);
        while (left.hasRemaining()) {
            checkDeadline();
            if (channel.write(left) == 0) {
                await(SelectionKey.OP_WRITE, deadline);
            }
        }
    }

    InputStream input() {
        return new InputStream() {
            @Override
            public int read() throws IOException {
                final byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(final byte[] bytes, final int offset, final int length)
                    throws IOException {
                if (length == 0) {
                    return 0;
                }
                final ByteBuffer buffer = ByteBuffer.wrap(bytes, offset, length);
                checkDeadline();
                int count = channel.read(buffer);
                while (count == 0) {
                    await(SelectionKey.OP_READ, deadline);
                    count = channel.read(buffer);
                }
                return count;
            }
        };
    }

    private void checkDeadline() throws HttpTimeoutException {
        if (deadline - System.nanoTime() <= 0) {
            throw new HttpTimeoutException("socket request timed out");
        }
    }

    private void await(final int operation, final long until) throws IOException {
        key.interestOps(operation);
        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                throw new ClosedByInterruptException();
            }
            final long remaining = until - System.nanoTime();
            if (remaining <= 0) {
                if (operation == SelectionKey.OP_CONNECT) {
                    throw new HttpConnectTimeoutException("socket connect timed out");
                }
                throw new HttpTimeoutException("socket request timed out");
            }
            if (selector.select(Math.max(1, Duration.ofNanos(remaining).toMillis())) > 0) {
                selector.selectedKeys().clear();
                return;
            }
        }
    }

    @Override
    public void close() throws IOException {
        try (selector) {
            channel.close();
        }
    }
}
