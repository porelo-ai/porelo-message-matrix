package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Provisioning.localPerson;
import static org.fuin.porelo.message.matrix.Provisioning.place;
import static org.fuin.porelo.message.matrix.RoomMembership.membersElsewhere;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.fuin.porelo.message.matrix.Provisioning.Place;

/** {@code part}: a person taken out of the project's room, their sign-in ended. */
final class PartService {

    private final Held held;

    private final OwnHomeserver home;

    PartService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    ObjectNode answer(final LifecycleRequest options, final Settings settings) throws Failure {
        return part(options, settings, held, home);
    }

    /** Removes a person from this project, locking the account only if no other project uses it. */
    private static ObjectNode part(
            final LifecycleRequest options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String person = localPerson(options, settings);
        final Place place = place(settings, held, home);
        final String server = AdminRoom.server(place.adminId());
        final String id = "@" + person + ":" + server;
        final String room = place.room(options.project());
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(room);
        final JsonNode member =
                place.admin().find(path + "/state/m.room.member/" + MatrixClient.segment(id));
        final String membership = member == null ? "" : member.path("membership").asText("");
        final ObjectNode answer = MatrixClient.JSON.createObjectNode();
        if (!("join".equals(membership) || "invite".equals(membership))) {
            return answer;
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
                ? answer.put("removed", id)
                : answer.put("kept", id).put("why", "a member of " + other + " too");
    }
}
