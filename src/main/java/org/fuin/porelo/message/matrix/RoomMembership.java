package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;

/** Finds and changes room membership for provisioning. */
final class RoomMembership {

    private RoomMembership() {}

    /** Whether {@code client}'s account has joined {@code room}. */
    static boolean joined(final MatrixClient client, final String room) throws Failure {
        for (final JsonNode id :
                client.get(Ask.of(MatrixRoutes.JOINED_ROOMS)).path("joined_rooms")) {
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

        final String membership = RoomMembers.membership(admin, room, account.userId());
        if ("join".equals(membership)) {
            return;
        }
        if (!"invite".equals(membership)) {
            RoomMembers.invite(admin, room, account.userId());
        }
        nobody.as(account.accessToken())
                .post(Ask.of(MatrixRoutes.JOIN, room), MatrixClient.JSON.createObjectNode());
    }
}
