package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A person's conversation in one local room: reading it, posting to it and waiting for a line meant
 * for this account, each from the position the account's last read kept.
 */
final class RoomService {

    private static final DateTimeFormatter UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm'Z'").withZone(ZoneOffset.UTC);

    /** The room command, its vault entry and room, the file to post, and the homeserver's port. */
    record Request(
            Verb verb, String entry, String room, @Nullable Path file, boolean all, int port) {

        Request {
            if ((verb == Verb.POST) != (file != null)) {
                throw new IllegalArgumentException("a post, and only a post, names its file");
            }
            if (all && verb != Verb.READ) {
                throw new IllegalArgumentException("only a read reads all lines");
            }
        }
    }

    /** What a room command does. */
    enum Verb {
        READ,
        POST,
        WAIT
    }

    /** Where the lines read go, and whether they all went: a position is kept only then. */
    interface Lines {

        void line(String line);

        boolean failed();
    }

    /** The account's token, read from the vault entry for the homeserver on the port. */
    @FunctionalInterface
    interface Credential {

        String token(String entry, int port) throws Failure;
    }

    /** One sync's complete text timeline and its next position. */
    private record Batch(String next, List<JsonNode> lines) {}

    private final Credential credential;

    private final StateDirectory stateDirectory;

    RoomService(final Credential credential, final StateDirectory stateDirectory) {
        this.credential = credential;
        this.stateDirectory = stateDirectory;
    }

    /** Reads, posts or waits in the requested room. */
    void run(final Request request, final Lines lines) throws Failure {
        final String token = credential.token(request.entry(), request.port());
        final MatrixClient client =
                new MatrixClient(
                        new Config(
                                URI.create("http://127.0.0.1:" + request.port()),
                                token,
                                null,
                                true));
        final String self =
                get(client, "/_matrix/client/v3/account/whoami").path("user_id").asText("");
        if (self.isEmpty()) {
            throw new Failure(Exit.PROTOCOL, "the homeserver did not say whose token this is");
        }
        final Path stateDir = stateDirectory.path();
        final Path dir = stateDir.resolve("room");
        final String key = PositionStore.key(client.config(), self + "\n" + request.room());
        final Path state = dir.resolve(key + ".since");
        if (request.verb() == Verb.WAIT) {
            final PositionStore.Position position = PositionStore.readPosition(state);
            final String since = requirePosition(position);
            membership(client, request.room(), position);
            waitFor(client, request.room(), self, since, lines);
            return;
        }
        try {
            Files.createDirectories(dir);
            try (FileChannel channel =
                            FileChannel.open(
                                    dir.resolve(key + ".lock"),
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.WRITE);
                    FileLock held = lock(channel)) {
                final PositionStore.Position position = PositionStore.readPosition(state);
                membership(client, request.room(), position);
                if (request.verb() == Verb.READ) {
                    read(client, request, self, position, state, lines);
                } else {
                    post(client, request, self, requirePosition(position));
                }
            }
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot use the room position");
        }
    }

    /** A missing or stale position must not silently skip the person's conversation. */
    private static void membership(
            final MatrixClient client, final String room, final PositionStore.Position position)
            throws Failure {
        final Set<String> joined = new HashSet<>();
        get(client, "/_matrix/client/v3/joined_rooms")
                .path("joined_rooms")
                .forEach(id -> joined.add(id.asText()));
        if (!position.rooms().isEmpty() && position.rooms().stream().noneMatch(joined::contains)) {
            throw new Failure(
                    Exit.CONFIG,
                    "the room position belongs to rooms this account is in no longer; the homeserver was reset or the account left them; remove the room position and read again");
        }
        if (!joined.contains(room)) {
            throw new Failure(Exit.NOT_PERMITTED, "the account is not in the requested room");
        }
    }

    /** The current room members and the names their room profiles show. */
    private static Map<String, String> members(final MatrixClient client, final String room)
            throws Failure {
        try {
            return Person.members(client, room);
        } catch (final Failure failure) {
            throw serverFailure(failure);
        }
    }

    /** A sync cut short by the server is completed before any decision about unread work. */
    private static Batch sync(
            final MatrixClient client,
            final String room,
            @Nullable final String since,
            final int timeout)
            throws Failure {
        final ObjectNode filter = MatrixClient.JSON.createObjectNode();
        final ObjectNode rooms = filter.putObject("room");
        rooms.putArray("rooms").add(room);
        rooms.putObject("timeline").put("limit", 100).putArray("types").add("m.room.message");
        rooms.putObject("state").putArray("types");
        rooms.putObject("ephemeral").putArray("types");
        final String path =
                "/_matrix/client/v3/sync?timeout="
                        + timeout
                        + "&filter="
                        + MatrixClient.segment(filter.toString())
                        + (since == null ? "" : "&since=" + MatrixClient.segment(since));
        final JsonNode answer = get(client, path);
        final String next = answer.path("next_batch").asText("");
        if (!next.matches("[\\x21-\\x7e]{1,4096}")) {
            throw new Failure(Exit.PROTOCOL, "the homeserver's sync named no usable next position");
        }
        final List<JsonNode> lines = new ArrayList<>();
        if (since != null) {
            final List<JsonNode> events;
            try {
                events =
                        PollService.timeline(
                                client,
                                room,
                                answer.path("rooms").path("join").path(room).path("timeline"),
                                since);
            } catch (final Failure failure) {
                throw serverFailure(failure);
            }
            lines.addAll(messages(room, events));
        }
        return new Batch(next, lines);
    }

    /** The complete timeline's text lines, counted once by their server identity. */
    static List<JsonNode> messages(final String room, final List<JsonNode> events) throws Failure {
        final List<JsonNode> lines = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (final JsonNode event : events) {
            if (!"m.room.message".equals(event.path("type").asText())
                    || (event.has("room_id") && !room.equals(event.path("room_id").asText()))) {
                continue;
            }
            final JsonNode identity = event.path("event_id");
            if (!identity.isTextual() || identity.asText().isEmpty()) {
                throw new Failure(Exit.PROTOCOL, "a room message has no event id");
            }
            if ("m.text".equals(event.path("content").path("msgtype").asText())
                    && event.path("content").path("body").isTextual()
                    && !"m.replace"
                            .equals(
                                    event.path("content")
                                            .path("m.relates_to")
                                            .path("rel_type")
                                            .asText())
                    && seen.add(identity.asText())) {
                lines.add(event);
            }
        }
        return lines;
    }

    /** Prints before saving, so a failed output never consumes unread work. */
    private static void read(
            final MatrixClient client,
            final Request request,
            final String self,
            final PositionStore.Position position,
            final Path state,
            final Lines lines)
            throws Failure {
        final Batch batch = sync(client, request.room(), position.since(), 0);
        if (position.since() != null) {
            final Map<String, String> members = members(client, request.room());
            for (final JsonNode event : batch.lines()) {
                if (request.all()
                        ? !self.equals(event.path("sender").asText())
                        : MeantFor.line(event, self, members)) {
                    lines.line(heading(event, members));
                    lines.line(event.path("content").path("body").asText());
                    lines.line("");
                }
            }
        }
        if (lines.failed()) {
            throw new Failure(Exit.TEMPORARY, "cannot write the room lines; position was kept");
        }
        PositionStore.writeAtomically(
                state,
                (batch.next() + "\n" + request.room() + "\n").getBytes(StandardCharsets.UTF_8),
                java.util.Objects.requireNonNull(state.getParent()));
    }

    /** Posts only after a complete check for unread work, without consuming that work. */
    private static void post(
            final MatrixClient client, final Request request, final String self, final String since)
            throws Failure {
        final Batch batch = sync(client, request.room(), since, 0);
        final Map<String, String> members = members(client, request.room());
        final long unread =
                batch.lines().stream().filter(line -> MeantFor.line(line, self, members)).count();
        if (unread != 0) {
            throw new Failure(
                    Exit.TEMPORARY,
                    unread
                            + " unread room line(s) are meant for this account; read before posting");
        }
        final String body;
        try {
            body =
                    SendService.utf8(
                            Files.readAllBytes(java.util.Objects.requireNonNull(request.file())),
                            "the room post");
        } catch (final IOException ex) {
            throw new Failure(Exit.USAGE, "cannot read the room post file");
        }
        final ObjectNode content =
                MatrixClient.JSON.createObjectNode().put("msgtype", "m.text").put("body", body);
        final MeantFor head = MeantFor.post(body, members, self);
        final ObjectNode mentions = content.putObject("m.mentions");
        final var users = mentions.putArray("user_ids");
        head.users().stream().sorted().forEach(users::add);
        if (head.room()) {
            mentions.put("room", true);
        }
        if (SendService.size(content) > SendService.CONTENT_BYTES) {
            throw new Failure(
                    Exit.DATA,
                    "the serialized room post exceeds " + SendService.CONTENT_BYTES + " bytes");
        }
        final String transaction =
                SendService.transactionId(
                        body.getBytes(StandardCharsets.UTF_8),
                        (self + "\n" + request.room() + "\n" + since)
                                .getBytes(StandardCharsets.UTF_8));
        final JsonNode answer;
        try {
            answer =
                    client.put(
                            "/_matrix/client/v3/rooms/"
                                    + MatrixClient.segment(request.room())
                                    + "/send/m.room.message/"
                                    + transaction,
                            content);
        } catch (final Failure failure) {
            throw serverFailure(failure);
        }
        if (!answer.path("event_id").isTextual()) {
            throw new Failure(Exit.PROTOCOL, "the homeserver accepted the post but named no event");
        }
    }

    /** Keeps progress in memory so the waking lines remain unread. */
    private static void waitFor(
            final MatrixClient client,
            final String room,
            final String self,
            final String since,
            final Lines lines)
            throws Failure {
        String from = since;
        while (true) {
            final Batch batch = sync(client, room, from, 30_000);
            final Map<String, String> members = members(client, room);
            boolean found = false;
            for (final JsonNode event : batch.lines()) {
                if (MeantFor.line(event, self, members)) {
                    lines.line(heading(event, members));
                    found = true;
                }
            }
            if (found) {
                if (lines.failed()) {
                    throw new Failure(Exit.TEMPORARY, "cannot write the room headings");
                }
                return;
            }
            from = batch.next();
        }
    }

    /** The server's timestamp and room display name are the line's attribution. */
    private static String heading(final JsonNode event, final Map<String, String> members) {
        final String sender = event.path("sender").asText();
        return "## "
                + UTC.format(Instant.ofEpochMilli(event.path("origin_server_ts").asLong()))
                + " — "
                + members.getOrDefault(sender, sender);
    }

    /** A first read must establish a position before a post or wait. */
    private static String requirePosition(final PositionStore.Position position) throws Failure {
        final String since = position.since();
        if (since == null) {
            throw new Failure(Exit.CONFIG, "no room position; run room read first");
        }
        return since;
    }

    /** Concurrent readers and posters must not overwrite each other's position. */
    private static FileLock lock(final FileChannel channel) throws IOException, Failure {
        try {
            final FileLock lock = channel.tryLock();
            if (lock != null) {
                return lock;
            }
        } catch (final OverlappingFileLockException ex) {
            throw new Failure(
                    Exit.TEMPORARY, "another room read or post for this account is running");
        }
        throw new Failure(Exit.TEMPORARY, "another room read or post for this account is running");
    }

    /** Server error text is untrusted and may echo the bearer credential. */
    private static JsonNode get(final MatrixClient client, final String path) throws Failure {
        try {
            return client.get(path);
        } catch (final Failure failure) {
            throw serverFailure(failure);
        }
    }

    /** Keeps the contract's exit code without an untrusted message or cause. */
    private static Failure serverFailure(final Failure failure) {
        return new Failure(
                failure.exitCode(),
                "the room homeserver request failed (exit " + failure.exitCode() + ")");
    }
}
