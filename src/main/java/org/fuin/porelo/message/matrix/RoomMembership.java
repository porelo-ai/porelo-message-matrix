package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Lifecycle.loopback;
import static org.fuin.porelo.message.matrix.Provisioning.Place;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Finds and changes room membership for provisioning. */
final class RoomMembership {

    private RoomMembership() {}

    /** Whether the login's account holds an invitation into the configured room. */
    static boolean invited(final MatrixClient asLogin, final String configuredRoom) throws Failure {
        final String roomId;
        if (configuredRoom.startsWith("#")) {
            final JsonNode found =
                    asLogin.find(
                            "/_matrix/client/v3/directory/room/"
                                    + MatrixClient.segment(configuredRoom));
            if (found == null) {
                return false;
            }
            roomId = found.path("room_id").asText("");
        } else {
            roomId = configuredRoom;
        }
        final String filter =
                "{\"room\":{\"timeline\":{\"limit\":0},\"state\":{\"types\":[]},"
                        + "\"ephemeral\":{\"types\":[]},\"account_data\":{\"types\":[]}},"
                        + "\"presence\":{\"types\":[]},\"account_data\":{\"types\":[]}}";
        final JsonNode sync =
                asLogin.get(
                        "/_matrix/client/v3/sync?timeout=0&filter=" + MatrixClient.segment(filter));
        return sync.path("rooms").path("invite").has(roomId);
    }

    /**
     * A person another project's room already has keeps their account as it is: the administrator
     * invites it into this room, once, and the person accepts in their own client. No password is
     * set, no session ended, and the nickname is the person's own.
     */
    static ObjectNode invited(
            final LifecycleRequest options,
            final Place place,
            final String person,
            final String id,
            final String room)
            throws Failure {
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(room);
        final JsonNode member =
                place.admin().find(path + "/state/m.room.member/" + MatrixClient.segment(id));
        final String membership = member == null ? "" : member.path("membership").asText("");
        if (!"join".equals(membership) && !"invite".equals(membership)) {
            place.admin()
                    .post(
                            path + "/invite",
                            MatrixClient.JSON.createObjectNode().put("user_id", id));
        }
        final boolean loopback = loopback(place.url());
        final String alias =
                ProjectRoom.alias(options.project(), AdminRoom.server(place.adminId()));
        final ObjectNode answer = MatrixClient.JSON.createObjectNode();
        final ObjectNode login = answer.putObject("login");
        login.put("homeserver", place.url().toString())
                .put("user", id)
                .put("room", alias)
                .put("loopback", Boolean.toString(loopback));
        if (loopback) {
            login.put("port", Integer.toString(place.url().getPort()));
        }
        answer.put("invited", true);
        answer.put(
                "shown",
                person
                        + " has a Matrix account here already, "
                        + id
                        + ", and is invited into "
                        + alias
                        + ": accept the invitation in the client signed in as "
                        + id
                        + "; the password stays as it is.");
        return answer;
    }

    static boolean joined(final MatrixClient client, final String room) throws Failure {
        for (final JsonNode id :
                client.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            if (room.equals(id.asText(""))) {
                return true;
            }
        }
        return false;
    }

    // --- clear
    // ------------------------------------------------------------------------------------------

    /**
     * Who is joined or invited in another project's room than {@code room}, each with that room's
     * alias: the rooms the administrator is in whose alias is a project's. A null {@code room}
     * includes every project.
     */
    static Map<String, String> membersElsewhere(
            final MatrixClient admin, final String server, @Nullable final String room)
            throws Failure {
        final Map<String, String> members = new HashMap<>();
        for (final JsonNode joined :
                admin.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            final String id = joined.asText("");
            if (id.isEmpty() || id.equals(room)) {
                continue;
            }
            final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(id);
            final JsonNode canonical = admin.find(path + "/state/m.room.canonical_alias");
            final String alias = canonical == null ? "" : canonical.path("alias").asText("");
            if (!alias.startsWith("#porelo-") || !alias.endsWith(":" + server)) {
                continue;
            }
            for (final JsonNode member : admin.get(path + "/members").path("chunk")) {
                final String membership = member.path("content").path("membership").asText("");
                if ("join".equals(membership) || "invite".equals(membership)) {
                    members.putIfAbsent(member.path("state_key").asText(""), alias);
                }
            }
        }
        return members;
    }

    /** Into the room: invited by the administrator and joined, unless it is in already. */
    static void joinRoom(
            final MatrixClient admin,
            final String room,
            final Accounts.Session account,
            final MatrixClient nobody)
            throws Failure {
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(room);
        final JsonNode member =
                admin.find(path + "/state/m.room.member/" + MatrixClient.segment(account.userId()));
        final String membership = member == null ? "" : member.path("membership").asText("");
        if ("join".equals(membership)) {
            return;
        }
        if (!"invite".equals(membership)) {
            admin.post(
                    path + "/invite",
                    MatrixClient.JSON.createObjectNode().put("user_id", account.userId()));
        }
        nobody.as(account.accessToken())
                .post(
                        "/_matrix/client/v3/join/" + MatrixClient.segment(room),
                        MatrixClient.JSON.createObjectNode());
    }
}
