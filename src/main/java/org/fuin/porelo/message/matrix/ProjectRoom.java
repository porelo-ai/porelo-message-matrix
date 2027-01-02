package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** A conversation's room, taken only when it is the one Porelo's own administrator made. */
final class ProjectRoom {

    /** A room somebody else made, which no later try changes; the reason names its maker. */
    static final class Foreign extends Failure {

        private static final long serialVersionUID = 1L;

        Foreign(final String reason) {
            super(Exit.CONFIG, reason);
        }
    }

    private static final Pattern USER_ID = Pattern.compile("@[^:\\s]+:\\S+");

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

        final JsonNode details = admin.get(Ask.of(MatrixRoutes.ROOM_DETAILS, roomId));
        final String creator = details.path("creator").asText("");
        if (!USER_ID.matcher(creator).matches()) {
            throw new Failure(
                    Exit.PROTOCOL, "the homeserver does not say who made " + roomId + ", " + alias);
        }
        if (!adminId.equals(creator)) {
            throw new Foreign(
                    notOurs(alias, roomId, "it was made by " + creator + ", not " + adminId));
        }
        final String joinRule = details.path("join_rules").asText("");
        final List<String> wrong = new ArrayList<>();
        if (!"invite".equals(joinRule)) {
            wrong.add("its join rule is " + joinRule + ", not invite");
        }
        if (!"forbidden".equals(details.path("guest_access").asText(""))) {
            wrong.add("guests are not forbidden");
        }
        if (!wrong.isEmpty()) {
            throw new Failure(Exit.CONFIG, notOurs(alias, roomId, String.join("; ", wrong)));
        }
        return roomId;
    }

    private static String notOurs(final String alias, final String roomId, final String why) {
        return alias
                + " names "
                + roomId
                + ", which is not the room Porelo made: "
                + why
                + ". Nobody is put into it. Remove the alias, or name another project";
    }
}
