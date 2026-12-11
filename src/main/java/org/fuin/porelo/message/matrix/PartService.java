package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Provisioning.localPerson;
import static org.fuin.porelo.message.matrix.Provisioning.place;
import static org.fuin.porelo.message.matrix.RoomMembership.membersElsewhere;

import com.fasterxml.jackson.databind.JsonNode;
import org.jspecify.annotations.Nullable;

/** {@code part}: a person taken out of the project's room, their sign-in ended. */
final class PartService {

    /** What {@code part} is asked: whom to take out of which project's room. */
    record Request(String project, String person, @Nullable String login, boolean loopbackOnly)
            implements Lifecycle.Request {}

    /** What became of the person's membership. */
    sealed interface Answer extends Lifecycle.Answer {

        /** Not in the room: nothing to do. */
        record Absent() implements Answer {}

        /** Taken out of the room, the account locked. */
        record Removed(String id) implements Answer {}

        /** Taken out of the room, the account kept for another project's room. */
        record Kept(String id, String why) implements Answer {}
    }

    private final Held held;

    private final OwnHomeserver home;

    PartService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    Answer answer(final Request request, final Settings settings) throws Failure {
        return part(request, settings, held, home);
    }

    /** Removes a person from this project, locking the account only if no other project uses it. */
    private static Answer part(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String person = localPerson(options.person(), settings);
        final Place place = place(settings, held, home);
        final String server = AdminRoom.server(place.adminId());
        final String id = "@" + person + ":" + server;
        final String room = place.room(options.project());
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(room);
        final JsonNode member =
                place.admin().find(path + "/state/m.room.member/" + MatrixClient.segment(id));
        final String membership = member == null ? "" : member.path("membership").asText("");
        if (!("join".equals(membership) || "invite".equals(membership))) {
            return new Answer.Absent();
        }
        final String other = membersElsewhere(place.admin(), server, room).get(id);
        // Locked before the kick: a run that fails between the two still finds the membership.
        if (other == null) {
            final String password = Accounts.password();
            AdminRoom.of(place.admin(), place.adminId()).setPassword(id, password);
            Accounts.logoutAll(place.nobody(), person, password);
        }
        place.admin().post(path + "/kick", MatrixClient.JSON.createObjectNode().put("user_id", id));
        return other == null
                ? new Answer.Removed(id)
                : new Answer.Kept(id, "a member of " + other + " too");
    }
}
