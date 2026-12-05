package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Lifecycle.loopback;
import static org.fuin.porelo.message.matrix.Provisioning.account;
import static org.fuin.porelo.message.matrix.Provisioning.displayName;
import static org.fuin.porelo.message.matrix.Provisioning.localPerson;
import static org.fuin.porelo.message.matrix.Provisioning.place;
import static org.fuin.porelo.message.matrix.RoomMembership.invited;
import static org.fuin.porelo.message.matrix.RoomMembership.joinRoom;
import static org.fuin.porelo.message.matrix.RoomMembership.membersElsewhere;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.fuin.porelo.message.matrix.Provisioning.Place;

/** {@code join}: a person in the project's room, with an account of their own to sign in with. */
final class JoinService {

    private final Held held;

    private final OwnHomeserver home;

    JoinService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    ObjectNode answer(final LifecycleRequest options, final Settings settings) throws Failure {
        return join(options, settings, held, home);
    }

    private static ObjectNode join(
            final LifecycleRequest options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String person = localPerson(options, settings);
        final Place place = place(settings, held, home);
        final String server = AdminRoom.server(place.adminId());
        final String id = "@" + person + ":" + server;
        final String password = Accounts.password();
        final String room = place.room(options.project());
        final Accounts.Session account;
        if (Accounts.available(place.nobody(), person)) {
            account =
                    Accounts.register(
                            place.nobody(),
                            person,
                            password,
                            place.registrationToken(settings, held, home));
        } else if (options.reset()
                || (partedFrom(place, room, id)
                        && !membersElsewhere(place.admin(), server, null).containsKey(id))) {
            AdminRoom.of(place.admin(), place.adminId()).setPassword(id, password);
            account =
                    options.token()
                            ? Accounts.alone(place.nobody(), person, password)
                            : Accounts.login(place.nobody(), person, password);
        } else if (!options.token()
                && membersElsewhere(place.admin(), server, room).containsKey(id)) {
            return invited(options, place, person, id, room);
        } else {
            throw new Failure(
                    Exit.NOT_PERMITTED,
                    "'"
                            + person
                            + "' has an account already; "
                            + (options.token()
                                    ? "a token needs its password, which --reset replaces"
                                    : "--reset gives it a new password"));
        }
        if (options.display() != null) {
            displayName(place.nobody(), account, options.display());
        }
        joinRoom(place.admin(), room, account, place.nobody());

        if (options.token()) {
            final ObjectNode answer = MatrixClient.JSON.createObjectNode();
            answer.putObject("login").put("user", account.userId()).put("room", room);
            answer.putObject("secrets").put(Config.ACCESS_TOKEN, account.accessToken());
            return answer;
        }

        final boolean loopback = loopback(place.url());
        final ObjectNode answer = MatrixClient.JSON.createObjectNode();
        final ObjectNode login = answer.putObject("login");
        login.put("homeserver", place.url().toString())
                .put("user", account.userId())
                .put(
                        "room",
                        ProjectRoom.alias(options.project(), AdminRoom.server(place.adminId())))
                .put("password", password)
                .put("loopback", Boolean.toString(loopback));
        if (loopback) {
            login.put("port", Integer.toString(place.url().getPort()));
        }
        answer.put(
                "shown",
                "Matrix login for "
                        + person
                        + ": homeserver "
                        + place.url()
                        + (loopback
                                ? " (on this machine's loopback - forward port "
                                        + place.url().getPort()
                                        + " to reach it)"
                                : "")
                        + ", user "
                        + account.userId()
                        + ", password "
                        + password
                        + ", room "
                        + ProjectRoom.alias(options.project(), AdminRoom.server(place.adminId()))
                        + ". The password is shown once.");
        return answer;
    }

    /**
     * Whether the administrator put {@code id} out of {@code room}, as {@code part} does. An
     * account that left by itself - a retired task's, deactivated - is not one, so no person takes
     * it over.
     */
    private static boolean partedFrom(final Place place, final String room, final String id)
            throws Failure {
        for (final JsonNode member :
                place.admin()
                        .get("/_matrix/client/v3/rooms/" + MatrixClient.segment(room) + "/members")
                        .path("chunk")) {
            if (id.equals(member.path("state_key").asText(""))) {
                return "leave".equals(member.path("content").path("membership").asText(""))
                        && place.adminId().equals(member.path("sender").asText(""))
                        // part kicks without a reason.
                        && member.path("content").path("reason").asText("").isEmpty();
            }
        }
        return false;
    }
}
