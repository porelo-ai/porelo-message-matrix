package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;

/** Finds and changes room membership for provisioning. */
final class RoomMembership {

    private RoomMembership() {}

    /** Whether {@code client}'s account has joined {@code room}. */
    static boolean joined(final MatrixClient client, final String room) throws Failure {
        for (final JsonNode id :
                client.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            if (room.equals(id.asText(""))) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code account} in {@code room}: invited by {@code admin} where it is not yet, then joined.
     */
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
