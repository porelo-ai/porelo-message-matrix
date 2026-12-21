package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.LoginRooms.checkRoom;
import static org.fuin.porelo.message.matrix.Place.roomId;
import static org.fuin.porelo.message.matrix.RoomMembership.joined;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** {@code members --conversation}: who is in the conversation's room, read only. */
final class MembersService {

    /** One member as Porelo shows it: a task and a login only where the id names them. */
    record Row(
            String id,
            String shown,
            String state,
            String kind,
            @Nullable String task,
            @Nullable String login) {}

    /** The conversation's room and who is in it; no room before setup made one. */
    record Answer(@Nullable String room, List<Row> members) implements Lifecycle.Answer {}

    private MembersService() {}

    /** Who is in the room {@code configuredRoom} names, which must hold {@code relay}. */
    static Answer membersIn(
            final MatrixClient asLogin,
            final String server,
            final String project,
            final String login,
            final String configuredRoom,
            final String relay)
            throws Failure {
        final String room;
        if (configuredRoom.startsWith("#")) {
            final JsonNode found =
                    asLogin.find(
                            "/_matrix/client/v3/directory/room/"
                                    + MatrixClient.segment(configuredRoom));
            if (found == null) {
                return Members.answer(configuredRoom, project, server, login, List.of());
            }
            room = roomId(found, configuredRoom);
        } else {
            room = configuredRoom;
        }
        if (!joined(asLogin, room)) {
            // Out of the room, a member list would be the one of the moment the login left.
            return Members.answer(configuredRoom, project, server, login, List.of());
        }
        checkRoom(asLogin, configuredRoom, room);
        final JsonNode relayIn =
                asLogin.find(
                        "/_matrix/client/v3/rooms/"
                                + MatrixClient.segment(room)
                                + "/state/m.room.member/"
                                + MatrixClient.segment(relay));
        if (relayIn == null || !"join".equals(relayIn.path("membership").asText(""))) {
            throw new Failure(
                    Exit.CONFIG,
                    configuredRoom
                            + " is not the room of the project "
                            + project
                            + ": its relay "
                            + relay
                            + " is not in it");
        }
        return Members.answer(configuredRoom, project, server, login, memberEvents(asLogin, room));
    }

    /** The room's joined and invited members' events, asked apart so no one who left comes. */
    private static List<JsonNode> memberEvents(final MatrixClient client, final String room)
            throws Failure {
        final List<JsonNode> events = new ArrayList<>();
        for (final String membership : List.of("join", "invite")) {
            for (final JsonNode event :
                    client.get(
                                    "/_matrix/client/v3/rooms/"
                                            + MatrixClient.segment(room)
                                            + "/members?membership="
                                            + membership)
                            .path("chunk")) {
                events.add(event);
            }
        }
        return events;
    }
}
