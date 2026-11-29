package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import org.jspecify.annotations.Nullable;

/**
 * What became of a message this account sent, as seen by the account it was for. A Matrix read
 * receipt means "read up to here", so a receipt on a later event counts as reading this one too.
 */
final class ReceiptService {

    /** Only the receipts of one room, and nothing else a sync could carry. */
    private static final String RECEIPTS_FILTER =
            """
            {"room":{"rooms":[%s],"timeline":{"limit":0},"state":{"types":[]},\
            "ephemeral":{"types":["m.receipt"]},"account_data":{"types":[]}},\
            "presence":{"types":[]},"account_data":{"types":[]}}""";

    private static final int PAGE = 100;

    /** How far past the event a receipt is looked for, before the answer is "cannot say". */
    private static final int MAX_PAGES = 20;

    /** The event asked about, and the account it was for, which Porelo names. */
    record Request(String eventId, String by) {}

    /**
     * {@code read} with when, {@code delivered}, or {@code unknown} with why: an answer, never a
     * failure.
     */
    record Answer(String state, @Nullable Long at, @Nullable String why) {

        static Answer unknown(final String why) {
            return new Answer("unknown", null, why);
        }
    }

    private final MatrixClient client;

    ReceiptService(final MatrixClient client) {
        this.client = client;
    }

    Answer state(final Request request) throws Failure {
        final String eventId = request.eventId();
        final String by = request.by();
        final String room = roomOf(client, eventId);
        if (room == null) {
            return Answer.unknown("no room this account is in holds " + eventId);
        }
        final String roomPath = "/_matrix/client/v3/rooms/" + MatrixClient.segment(room);
        final JsonNode receipt = receiptOf(client, room, by);
        if (receipt != null) {
            final String readUpTo = receipt.path("event").asText();
            final long at = receipt.path("ts").asLong();
            if (readUpTo.equals(eventId) || isAfter(client, roomPath, eventId, readUpTo)) {
                return new Answer("read", at, null);
            }
        }
        final JsonNode member =
                client.find(roomPath + "/state/m.room.member/" + MatrixClient.segment(by));
        if (member != null && "join".equals(member.path("membership").asText())) {
            return new Answer("delivered", null, null);
        }
        return Answer.unknown(
                by
                        + " is not in the room"
                        + (member == null
                                ? ""
                                : " (membership: " + member.path("membership").asText() + ")"));
    }

    /**
     * The joined room that holds the event - the project's one room - or null when none does. The
     * room is taken from the event's own {@code room_id}, never from the path it was asked under:
     * Tuwunel answers an event asked for under any room the account is in.
     */
    static @Nullable String roomOf(final MatrixClient client, final String eventId) throws Failure {
        for (final JsonNode room :
                client.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            final String roomId = room.asText();
            final JsonNode event =
                    client.find(
                            "/_matrix/client/v3/rooms/"
                                    + MatrixClient.segment(roomId)
                                    + "/event/"
                                    + MatrixClient.segment(eventId));
            if (event != null && roomId.equals(event.path("room_id").asText())) {
                return roomId;
            }
        }
        return null;
    }

    /**
     * The account's public read receipt in the room: the event it has read up to and when, or null.
     * A separate sync without a position, so it never moves what {@code poll} has seen.
     */
    private static @Nullable JsonNode receiptOf(
            final MatrixClient client, final String room, final String by) throws Failure {
        final String filter;
        try {
            filter = String.format(RECEIPTS_FILTER, MatrixClient.JSON.writeValueAsString(room));
        } catch (final JacksonException ex) {
            throw new IllegalStateException("A room id could not be written as JSON", ex);
        }
        final JsonNode sync =
                client.get(
                        "/_matrix/client/v3/sync?timeout=0&filter=" + MatrixClient.segment(filter));
        for (final JsonNode ephemeral :
                sync.path("rooms").path("join").path(room).path("ephemeral").path("events")) {
            if (!"m.receipt".equals(ephemeral.path("type").asText())) {
                continue;
            }
            for (final var entry : ephemeral.path("content").properties()) {
                final JsonNode receipt = entry.getValue().path("m.read").path(by);
                // A receipt in a thread says nothing about the room's main timeline, where messages
                // are.
                final String thread = receipt.path("thread_id").asText("main");
                if (receipt.isObject() && "main".equals(thread)) {
                    return MatrixClient.JSON
                            .createObjectNode()
                            .put("event", entry.getKey())
                            .put("ts", receipt.path("ts").asLong());
                }
            }
        }
        return null;
    }

    /**
     * Whether {@code later} comes after {@code eventId} in the room, looked for a bounded way
     * forward.
     */
    private static boolean isAfter(
            final MatrixClient client,
            final String roomPath,
            final String eventId,
            final String later)
            throws Failure {
        final JsonNode context =
                client.find(roomPath + "/context/" + MatrixClient.segment(eventId) + "?limit=0");
        if (context == null) {
            return false;
        }
        String from = context.path("end").asText("");
        for (int page = 0; page < MAX_PAGES && !from.isEmpty(); page++) {
            final JsonNode messages =
                    client.get(
                            roomPath
                                    + "/messages?dir=f&limit="
                                    + PAGE
                                    + "&from="
                                    + MatrixClient.segment(from));
            for (final JsonNode event : messages.path("chunk")) {
                if (later.equals(event.path("event_id").asText())) {
                    return true;
                }
            }
            if (messages.path("chunk").isEmpty()) {
                return false;
            }
            from = messages.path("end").asText("");
        }
        return false;
    }
}
