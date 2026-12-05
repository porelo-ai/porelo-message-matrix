package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.InboundWriter.deliver;
import static org.fuin.porelo.message.matrix.InboundWriter.handDirect;
import static org.fuin.porelo.message.matrix.PositionStore.Position;
import static org.fuin.porelo.message.matrix.PositionStore.key;
import static org.fuin.porelo.message.matrix.PositionStore.mark;
import static org.fuin.porelo.message.matrix.PositionStore.readPosition;
import static org.fuin.porelo.message.matrix.PositionStore.sha256;
import static org.fuin.porelo.message.matrix.PositionStore.tryLock;
import static org.fuin.porelo.message.matrix.PositionStore.writeAtomically;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One sync, and every new Porelo message in the account's rooms written into the inbound directory
 * as {@code <name>.json} beside its {@code <name>.json.sig}, each whole or not at all. Where the
 * last poll stopped is the transport's own state, saved only once the files are written: a crash
 * delivers a message twice, which Porelo drops by its id, and never skips one.
 */
final class PollService {

    /**
     * Only messages, and nothing Porelo has no use for: no presence, no account data, no typing.
     */
    private static final String FILTER =
            """
            {"room":{"timeline":{"types":["m.room.message","m.room.encrypted"],"limit":100},"state":{"types":[]},\
            "ephemeral":{"types":[]},"account_data":{"types":[]}},\
            "presence":{"types":[]},"account_data":{"types":[]}}""";

    private static final int PAGE = 100;

    /**
     * The longest a poll waits on the homeserver for something new: well inside the client's
     * request limit.
     */
    static final int MAX_WAIT_SECONDS = 30;

    /** The longest a sync is held open, by a poll or by {@code room wait}, and a margin. */
    private static final Duration OUTLASTING_A_SYNC = Duration.ofSeconds(MAX_WAIT_SECONDS + 15L);

    /**
     * {@code scaled}, never below a held sync and a margin: a smaller factor would otherwise end a
     * request, or a wait for a poll, while a healthy sync is still held.
     */
    static Duration outlastingASync(final Duration scaled) {
        return scaled.compareTo(OUTLASTING_A_SYNC) < 0 ? OUTLASTING_A_SYNC : scaled;
    }

    /**
     * Where to write what arrives, and what, waiting up to {@code waitSeconds} seconds for
     * something new. With {@code central}, a central homeserver's account.
     */
    record Request(Path inbound, Mode mode, int waitSeconds, boolean central) {

        Request {
            if (waitSeconds < 0 || waitSeconds > MAX_WAIT_SECONDS) {
                throw new IllegalArgumentException(
                        "a poll waits 0 to " + MAX_WAIT_SECONDS + " seconds, not " + waitSeconds);
            }
        }
    }

    /**
     * What a poll delivers: the room's messages; a person's words in the room too; or, with a
     * task's token, only its direct chats with people.
     */
    enum Mode {
        ROOM,
        PERSONS,
        DIRECT
    }

    private final MatrixClient client;

    private final StateDirectory stateDirectory;

    /** The state directory is resolved only once the homeserver has said whose token this is. */
    PollService(final MatrixClient client, final StateDirectory stateDirectory) {
        this.client = client;
        this.stateDirectory = stateDirectory;
    }

    /** Polls once, and answers the room messages that were not delivered, each with why. */
    List<String> poll(final Request request) throws Failure {
        final String userId =
                client.get("/_matrix/client/v3/account/whoami").path("user_id").asText("");
        if (userId.isEmpty()) {
            throw new Failure(Exit.PROTOCOL, "the homeserver did not say whose token this is");
        }
        final Path stateDir = stateDirectory.path();
        final String key = key(client.config(), userId);
        try {
            Files.createDirectories(stateDir);
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot create the state directory " + stateDir + ": " + ex.getMessage(),
                    ex);
        }
        // Shared with every other poll, and refused while a backup copies the positions: none
        // moves between that copy and the backup.
        try (FileChannel keep = Keep.lockFile(stateDir);
                FileLock kept = Keep.shared(keep, stateDir);
                FileChannel lockFile =
                        FileChannel.open(
                                stateDir.resolve(key + ".lock"),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE);
                FileLock lock = tryLock(lockFile)) {
            return poll(client, userId, request, stateDir, stateDir.resolve(key + ".since"));
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot use the state in " + stateDir + ": " + ex.getMessage(),
                    ex);
        }
    }

    /** Answers the room messages that were not delivered, each with why, by sender and room. */
    private static List<String> poll(
            final MatrixClient client,
            final String self,
            final Request request,
            final Path stateDir,
            final Path state)
            throws Failure {
        final String central = request.central() ? AdminRoom.server(self) : null;
        final int wait = request.waitSeconds();
        final PollContext context = new PollContext(self, central, request, stateDir, state);
        final Position position = readPosition(state);
        final String since = position.since();
        final List<String> joined = new ArrayList<>();
        client.get("/_matrix/client/v3/joined_rooms")
                .path("joined_rooms")
                .forEach(room -> joined.add(room.asText()));
        // A homeserver answers a position from an earlier database as if it were current, with
        // nothing new
        // in it: whatever was sent there before this poll would be lost without a word.
        if (position.takenOnlyInRoomsOutside(joined)) {
            throw new Failure(
                    Exit.CONFIG,
                    "the sync position in "
                            + state
                            + " was taken in rooms this account is in"
                            + " no longer ("
                            + String.join(", ", position.rooms())
                            + "): the homeserver was reset, or the account"
                            + " was taken out of them. Remove "
                            + state
                            + " to poll the rooms it is in now from their start");
        }
        final List<String> skipped = new ArrayList<>();
        // A first sync answers at once whatever it is asked; only one from a position can wait for
        // news.
        final long deadline = System.nanoTime() + wait * 1_000_000_000L;
        String from = since;
        while (true) {
            final long remaining =
                    from == null ? 0 : Math.max(0, (deadline - System.nanoTime()) / 1_000_000L);
            final int handed =
                    once(client, context, new SyncState(remaining, from, joined), skipped);
            // A homeserver ends its wait on anything new for the account, a read receipt too,
            // though the filter
            // leaves it out of the answer: an answer with nothing in it is no news, and the wait
            // goes on.
            if (handed > 0
                    || !skipped.isEmpty()
                    || from == null
                    || wait == 0
                    || deadline - System.nanoTime() <= 0) {
                return skipped;
            }
            from = readPosition(state).since();
        }
    }

    /**
     * One sync from a position, waiting up to the given milliseconds: what it brings is written
     * into inbound and the position saved after it. Answers how many messages were handed over.
     */
    private static int once(
            final MatrixClient client,
            final PollContext context,
            final SyncState syncState,
            final List<String> skipped)
            throws Failure {
        final String self = context.self();
        final String central = context.central();
        final boolean persons = context.request().mode() == Mode.PERSONS;
        final boolean direct = context.request().mode() == Mode.DIRECT;
        final long timeoutMillis = syncState.timeoutMillis();
        final String since = syncState.since();
        final List<String> joined = syncState.joined();
        final Path inbound = context.request().inbound();
        final Path stateDir = context.stateDir();
        final Path state = context.state();
        final StringBuilder path =
                new StringBuilder("/_matrix/client/v3/sync?timeout=")
                        .append(timeoutMillis)
                        .append("&filter=")
                        .append(MatrixClient.segment(FILTER));
        if (since != null) {
            path.append("&since=").append(MatrixClient.segment(since));
        }
        final JsonNode sync = client.get(path.toString());
        final String next = sync.path("next_batch").asText("");
        if (next.isEmpty()) {
            throw new Failure(Exit.PROTOCOL, "the sync answered no next_batch");
        }
        int handed = 0;
        // The names each room's members show, asked once in this sync for the heads people type.
        final Map<String, Map<String, String>> shown = new HashMap<>();
        // A task's direct chats: answer the invitations first, so a chat a person just opened is
        // joined and read now.
        final Map<String, Set<String>> directRooms = new java.util.HashMap<>();
        final Path toRead = stateDir.resolve("chats-to-read");
        if (direct) {
            final List<String> chatsJoined = new ArrayList<>();
            try {
                skipped.addAll(
                        Direct.answerInvitations(
                                client,
                                self,
                                central,
                                sync.path("rooms").path("invite"),
                                chatsJoined));
            } finally {
                // Marked until read, so a poll failing after the join leaves the chat to the next.
                for (final String chat : chatsJoined) {
                    mark(toRead.resolve(sha256(self + "\n" + chat)), stateDir);
                }
            }
            directRooms.putAll(Direct.rooms(client, self));
        }
        // Paging back from a cut-short timeline can return events the timeline holds too: each is
        // handled once.
        final Set<String> seen = new HashSet<>();
        for (final String chat : directRooms.values().stream().flatMap(Set::stream).toList()) {
            final Path mark = toRead.resolve(sha256(self + "\n" + chat));
            if (!Files.exists(mark)) {
                continue;
            }
            // What the person said before the join lies before the position the next poll starts
            // at.
            for (final JsonNode event : before(client, chat, next, skipped)) {
                if (seen.add(event.path("event_id").asText(""))
                        && handDirect(
                                client, self, central, chat, event, inbound, stateDir, skipped)) {
                    handed++;
                }
            }
            try {
                Files.deleteIfExists(mark);
            } catch (final IOException ex) {
                throw new Failure(
                        Exit.TEMPORARY,
                        "cannot note the direct chat " + chat + " read: " + ex.getMessage(),
                        ex);
            }
        }
        for (final Map.Entry<String, JsonNode> room :
                sync.path("rooms").path("join").properties()) {
            // With --direct only the task's direct chats are read: the project's room is the
            // relay's to read.
            final String person = direct ? Direct.person(directRooms, room.getKey()) : null;
            if (direct && person == null) {
                continue;
            }
            for (final JsonNode event :
                    timeline(client, room.getKey(), room.getValue().path("timeline"), since)) {
                if (!seen.add(event.path("event_id").asText(""))) {
                    continue;
                }
                if (direct) {
                    if (handDirect(
                            client,
                            self,
                            central,
                            room.getKey(),
                            event,
                            inbound,
                            stateDir,
                            skipped)) {
                        handed++;
                    }
                    continue;
                }
                // A client that encrypts - nheko in a chat it opens - writes words nobody here can
                // read: said, not lost.
                if ("m.room.encrypted".equals(event.path("type").asText())) {
                    if (!self.equals(event.path("sender").asText(""))) {
                        skipped.add(
                                "an encrypted message, which Porelo cannot read (write in a chat without encryption):"
                                        + " from "
                                        + event.path("sender").asText("?")
                                        + " in "
                                        + room.getKey());
                    }
                    continue;
                }
                // Other event types are room business - joins, names - and never a message to
                // deliver.
                if (!"m.room.message".equals(event.path("type").asText())) {
                    continue;
                }
                // The poller writes in the room only to answer a person for Porelo; handed back,
                // that answer would reach every task.
                if (self.equals(event.path("sender").asText(""))) {
                    continue;
                }
                if (deliver(event, inbound, stateDir)) {
                    handed++;
                    continue;
                }
                // Not Porelo's own: a person's words, for the tasks it names - or said here why
                // not.
                final String why =
                        persons
                                ? Person.deliver(
                                        client,
                                        self,
                                        room.getKey(),
                                        event,
                                        inbound,
                                        stateDir,
                                        central,
                                        null,
                                        shown)
                                : "not a Porelo message (poll --persons hands a person's words over): from "
                                        + event.path("sender").asText("?")
                                        + " in "
                                        + room.getKey();
                if (why == null) {
                    handed++;
                } else {
                    skipped.add(why);
                }
            }
        }
        writeAtomically(
                state,
                (next + "\n" + String.join("\n", joined))
                        .strip()
                        .concat("\n")
                        .getBytes(StandardCharsets.UTF_8),
                stateDir);
        return handed;
    }

    /** The fixed account, delivery request, and state files of one poll. */
    private record PollContext(
            String self, @Nullable String central, Request request, Path stateDir, Path state) {}

    /** The position, room set, and remaining wait of one sync. */
    private record SyncState(long timeoutMillis, @Nullable String since, List<String> joined) {}

    private static final String MESSAGES = "{\"types\":[\"m.room.message\",\"m.room.encrypted\"]}";

    /**
     * What was said in a chat before a position, oldest first: one page back, since a chat a person
     * just opened holds a few lines; more are named on {@code skipped}, not read to the start.
     */
    private static List<JsonNode> before(
            final MatrixClient client,
            final String chat,
            final String position,
            final List<String> skipped)
            throws Failure {
        final JsonNode page =
                client.get(
                        "/_matrix/client/v3/rooms/"
                                + MatrixClient.segment(chat)
                                + "/messages?dir=b&limit="
                                + PAGE
                                + "&filter="
                                + MatrixClient.segment(MESSAGES)
                                + "&from="
                                + MatrixClient.segment(position));
        final List<JsonNode> events = new ArrayList<>();
        page.path("chunk").forEach(events::add);
        if (events.size() >= PAGE && !page.path("end").asText("").isEmpty()) {
            skipped.add(
                    "the direct chat "
                            + chat
                            + " held more than "
                            + PAGE
                            + " lines before the task joined it; only the newest "
                            + PAGE
                            + " are handed over");
        }
        return events.reversed();
    }

    /**
     * The room's new events, oldest first. A sync may cut a busy timeline short; what it left out
     * is paged backwards down to where the last poll stopped, so nothing is skipped.
     */
    static List<JsonNode> timeline(
            final MatrixClient client,
            final String room,
            final JsonNode timeline,
            @Nullable final String since)
            throws Failure {
        final List<JsonNode> events = new ArrayList<>();
        if (timeline.path("limited").asBoolean(false) && timeline.path("prev_batch").isTextual()) {
            final List<JsonNode> older = new ArrayList<>();
            String from = timeline.path("prev_batch").asText();
            while (true) {
                final StringBuilder path =
                        new StringBuilder("/_matrix/client/v3/rooms/")
                                .append(MatrixClient.segment(room))
                                .append("/messages?dir=b&limit=")
                                .append(PAGE)
                                .append("&filter=")
                                .append(MatrixClient.segment(MESSAGES))
                                .append("&from=")
                                .append(MatrixClient.segment(from));
                if (since != null) {
                    path.append("&to=").append(MatrixClient.segment(since));
                }
                final JsonNode page = client.get(path.toString());
                page.path("chunk").forEach(older::add);
                final String end = page.path("end").asText("");
                if (end.isEmpty() || end.equals(from) || page.path("chunk").isEmpty()) {
                    break;
                }
                from = end;
            }
            events.addAll(older.reversed());
        }
        timeline.path("events").forEach(events::add);
        return events;
    }
}
