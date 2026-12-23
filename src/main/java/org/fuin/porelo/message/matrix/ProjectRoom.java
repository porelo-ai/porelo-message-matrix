package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A conversation's room, taken only when it is the one Porelo's own administrator made. */
final class ProjectRoom {

    private ProjectRoom() {}

    /**
     * The room an alias names, taken only if it is the one Porelo would have made: created by
     * Porelo's own administrator, invite-only and closed to guests. Anybody else able to claim the
     * alias first - a person's account - would otherwise have the project's tasks and people put
     * into a room of their making.
     */
    static String ours(
            final MatrixClient admin, final String adminId, final String alias, final String roomId)
            throws Failure {

        String creator = null;
        @Nullable JsonNode joinRules;
        @Nullable JsonNode guestAccess;
        try {
            // The room's first event is its creation; who sent it made the room, in every room
            // version.
            for (final JsonNode event :
                    admin.get(
                                    Ask.of(MatrixRoutes.MESSAGES, roomId)
                                            .with("dir", "f")
                                            .with("limit", "5"))
                            .path("chunk")) {
                if ("m.room.create".equals(event.path("type").asText(""))) {
                    creator = event.path("sender").asText("");
                }
            }
            joinRules = admin.find(Ask.of(MatrixRoutes.STATE, roomId, "m.room.join_rules"));
            guestAccess = admin.find(Ask.of(MatrixRoutes.STATE, roomId, "m.room.guest_access"));
        } catch (final Failure failure) {
            if (failure.exitCode() != Exit.NOT_PERMITTED) {
                throw failure;
            }
            throw new Failure(
                    Exit.CONFIG,
                    alias
                            + " names "
                            + roomId
                            + ", which is not the room Porelo made: "
                            + adminId
                            + " is not in it. Nobody is put into it. Remove the alias, or name another project",
                    failure);
        }
        final String joinRule = joinRules == null ? "" : joinRules.path("join_rule").asText("");
        final List<String> wrong = new ArrayList<>();
        if (!adminId.equals(creator)) {
            wrong.add("it was made by " + creator + ", not " + adminId);
        }
        if (!"invite".equals(joinRule)) {
            wrong.add("its join rule is " + joinRule + ", not invite");
        }
        if (guestAccess == null
                || !"forbidden".equals(guestAccess.path("guest_access").asText(""))) {
            wrong.add("guests are not forbidden");
        }
        if (!wrong.isEmpty()) {
            throw new Failure(
                    Exit.CONFIG,
                    alias
                            + " names "
                            + roomId
                            + ", which is not the room Porelo made: "
                            + String.join("; ", wrong)
                            + ". Nobody is put into it. Remove the alias, or name another project");
        }
        return roomId;
    }
}
