package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/**
 * {@code hold}: the homeserver account's long-running holder of the feature {@code matrix}. It
 * holds from its start, counts the rooms the administrator keeps, and lets go only at a counted
 * zero; the verbs that make or remove rooms reach it on a socket only this account opens.
 */
final class Hold {

    /** How often the rooms are counted again without a wake, before {@code limits.polling}. */
    static final Duration RECOUNT = Duration.ofSeconds(60);

    /** How long one wake's request may take to arrive whole. */
    private static final Duration REQUEST = Duration.ofSeconds(5);

    private static final String ADOPTED =
            "the homeserver stood here before the gate and keeps its rooms without it: nothing to"
                    + " hold";

    private Hold() {}

    /** Counts the rooms the homeserver keeps; fails when it cannot. */
    interface Rooms {
        int count() throws Failure;
    }

    static void run(
            final List<String> args,
            final Map<String, String> env,
            final PrintStream out,
            final PrintStream err)
            throws Failure {
        if (args.equals(List.of("--gate-only"))) {
            // systemd's ExecCondition: any exit from 1 to 254 skips the unit, 255 fails it.
            final boolean gated;
            final boolean adopted;
            try {
                gated = Expel.gated(env);
                adopted = Expel.adopted(env);
            } catch (final Failure failure) {
                throw new Failure(255, String.valueOf(failure.getMessage()), failure);
            }
            if (!gated) {
                throw new Failure(1, "the homeserver is not behind the gate: nothing to hold");
            }
            if (adopted) {
                throw new Failure(1, ADOPTED);
            }
            return;
        }
        if (!args.isEmpty()) {
            throw new Failure(Exit.USAGE, "usage: hold [--gate-only]");
        }
        if (!Expel.gated(env)) {
            throw new Failure(Exit.CONFIG, "hold is for the homeserver behind the gate");
        }
        if (Expel.adopted(env)) {
            throw new Failure(Exit.CONFIG, ADOPTED);
        }
        final Path socket = socket(env);
        final Holder holder = new Holder(MatrixFeature.lock(env), Clock.systemUTC(), err);
        // systemd stops the holder with SIGTERM: the record goes before the lock does.
        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                () -> {
                                    try {
                                        holder.close();
                                    } catch (final Failure failure) {
                                        err.println(Main.NAME + ": hold: " + failure.getMessage());
                                    }
                                }));
        serve(holder, () -> administratorRooms(env), socket, Limits.polling(RECOUNT), err);
    }

    /** The socket the verbs wake the holder on, in this account's runtime directory. */
    static Path socket(final Map<String, String> env) throws Failure {
        final String runtime = env.get("XDG_RUNTIME_DIR");
        if (runtime == null || !Path.of(runtime).isAbsolute()) {
            throw new Failure(Exit.CONFIG, "hold needs an absolute XDG_RUNTIME_DIR");
        }
        return Path.of(runtime).resolve("porelo-matrix-hold").resolve("hold.sock");
    }

    /**
     * Holds at once, then answers wakes and counts again every {@code recount} until the process is
     * stopped or the thread interrupted. A count that fails keeps the hold as it stands.
     */
    static void serve(
            final Holder holder,
            final Rooms rooms,
            final Path socket,
            final Duration recount,
            final PrintStream err)
            throws Failure {
        holder.provisional();
        try (ServerSocketChannel server = listen(socket)) {
            long next = 0;
            while (!Thread.currentThread().isInterrupted()) {
                if (System.nanoTime() - next >= 0) {
                    try {
                        recount(holder, rooms, err);
                    } catch (final Failure kept) {
                        // Said by recount; the hold stays as it stands until a count succeeds.
                    }
                    next = System.nanoTime() + recount.toNanos();
                }
                final @Nullable SocketChannel connection = accept(server, next);
                if (connection != null) {
                    try (connection) {
                        answer(holder, rooms, connection, err);
                    } catch (final IOException gone) {
                        // One client gone before its answer ends nothing: the hold serves on.
                        err.println(
                                Main.NAME + ": hold: a request ended early: " + gone.getMessage());
                    }
                }
            }
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.UNAVAILABLE, "hold cannot serve " + socket + ": " + ex.getMessage(), ex);
        }
    }

    private static ServerSocketChannel listen(final Path socket) throws IOException {
        final Path dir = socket.toAbsolutePath().getParent();
        if (dir == null) {
            throw new IOException(socket + " has no directory");
        }
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(
                    dir,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        }
        GateFiles.owned(dir);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(dir, LinkOption.NOFOLLOW_LINKS)
                        .equals(PosixFilePermissions.fromString("rwx------"))) {
            throw new IOException(dir + " is not this account's private directory");
        }
        // Left by a holder that ended; the private directory keeps anybody else from placing it.
        Files.deleteIfExists(socket);
        final ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(socket));
        return server;
    }

    /** The next connection, or null once {@code until} (a nanoTime) has passed. */
    private static @Nullable SocketChannel accept(
            final ServerSocketChannel server, final long until) throws IOException {
        final long wait = Math.max(1, TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime()));
        server.configureBlocking(false);
        try (var selector = java.nio.channels.Selector.open()) {
            server.register(selector, java.nio.channels.SelectionKey.OP_ACCEPT);
            if (selector.select(wait) == 0) {
                return null;
            }
        }
        final SocketChannel connection = server.accept();
        if (connection != null) {
            connection.configureBlocking(true);
        }
        return connection;
    }

    /** One wake: {@code hold} or {@code recount}, answered with one JSON line. */
    private static void answer(
            final Holder holder,
            final Rooms rooms,
            final SocketChannel connection,
            final PrintStream err)
            throws IOException {
        final ObjectNode answer = MatrixClient.JSON.createObjectNode();
        final String request = readLine(connection);
        try {
            switch (request) {
                case "hold" -> holder.provisional();
                case "recount" -> answer.put("rooms", recount(holder, rooms, err));
                // The whole homeserver was cleared, its volume with it: no room is left to count.
                case "cleared" -> holder.count(0);
                default -> answer.put("error", "unknown request");
            }
        } catch (final Failure failure) {
            answer.put("error", String.valueOf(failure.getMessage()));
        }
        answer.put("held", holder.holds());
        Channels.newOutputStream(connection)
                .write((answer + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static String readLine(final SocketChannel connection) throws IOException {
        final Thread watch =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try {
                                        Thread.sleep(REQUEST);
                                        connection.close();
                                    } catch (final InterruptedException | IOException done) {
                                        // Answered in time, or already closed.
                                    }
                                });
        try {
            final String line =
                    new BufferedReader(
                                    new InputStreamReader(
                                            Channels.newInputStream(connection),
                                            StandardCharsets.UTF_8),
                                    64)
                            .readLine();
            return line == null ? "" : line.strip();
        } finally {
            watch.interrupt();
        }
    }

    /** Counts and brings the hold in line; a count that fails keeps the hold and says why. */
    private static int recount(final Holder holder, final Rooms rooms, final PrintStream err)
            throws Failure {
        final int count;
        try {
            count = rooms.count();
        } catch (final Failure failure) {
            err.println(
                    Main.NAME
                            + ": hold: cannot count the rooms, the hold stays: "
                            + failure.getMessage());
            throw failure;
        }
        try {
            holder.count(count);
        } catch (final Failure failure) {
            err.println(Main.NAME + ": hold: " + failure.getMessage());
            throw failure;
        }
        return count;
    }

    /**
     * Every room the administrator is joined to but its own admin room: a room left without its
     * alias by a crash counts too.
     */
    static int administratorRooms(final Map<String, String> env) throws Failure {
        final MatrixClient admin;
        try {
            admin =
                    new GateHomeserver(env)
                            .client(
                                    GateFiles.readToken(
                                            GateFiles.directory(env).resolve("admin-token")));
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.TEMPORARY,
                    "cannot reach the homeserver behind the gate: " + ex.getMessage(),
                    ex);
        }
        return countRooms(admin);
    }

    /** The rooms {@code admin} is joined to, its {@code #admins} room left out. */
    static int countRooms(final MatrixClient admin) throws Failure {
        final String self =
                admin.get("/_matrix/client/v3/account/whoami").path("user_id").asText("");
        final String adminRoom = "#admins:" + AdminRoom.server(self);
        int count = 0;
        for (final JsonNode joined :
                admin.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            final String id = joined.asText("");
            if (id.isEmpty()) {
                continue;
            }
            final JsonNode alias =
                    admin.find(
                            "/_matrix/client/v3/rooms/"
                                    + MatrixClient.segment(id)
                                    + "/state/m.room.canonical_alias");
            if (alias == null || !adminRoom.equals(alias.path("alias").asText())) {
                count++;
            }
        }
        return count;
    }
}
