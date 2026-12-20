package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralLogin;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.checkCentralRoom;
import static org.fuin.porelo.message.matrix.Place.client;
import static org.fuin.porelo.message.matrix.Place.place;
import static org.fuin.porelo.message.matrix.Place.roomId;
import static org.fuin.porelo.message.matrix.ProjectAccounts.central;
import static org.fuin.porelo.message.matrix.ProjectAccounts.loginId;
import static org.fuin.porelo.message.matrix.RoomMembership.joined;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** {@code members}: who is in the project's room, read only. */
final class MembersService {

    /** What {@code members} is asked: the project, and on a central homeserver the login. */
    record Request(String project, @Nullable String login, boolean loopbackOnly)
            implements Lifecycle.Request {}

    /** One member as Porelo shows it: a task and a login only where the id names them. */
    record Row(
            String id,
            String shown,
            String state,
            String kind,
            @Nullable String task,
            @Nullable String login) {}

    /** The project's room and who is in it; no room before setup made one. */
    record Answer(@Nullable String room, List<Row> members) implements Lifecycle.Answer {}

    private final Held held;

    private final OwnHomeserver home;

    MembersService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    Answer answer(final Request request, final Settings settings) throws Failure {
        return members(request, settings, held, home);
    }

    /**
     * Who is in the project's room, read and never changed: on the account's own homeserver as its
     * administrator in the administrator's own room, on a central homeserver as the login in the
     * room configured for it, which must be closed and hold this project's relay.
     */
    private static Answer members(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String token = java.util.Objects.requireNonNullElse(held.adminToken(), "").strip();
        final URI central = settings.homeserver();
        if (central != null) {
            // The login is checked as for every central verb, before anything is answered.
            final String login = centralLogin(options.login(), held, home);
            if (token.isEmpty()) {
                return Members.answer(
                        Objects.requireNonNull(settings.room()),
                        options.project(),
                        "",
                        login,
                        List.of());
            }
            return membersCentral(options, settings, held, home, central, token, login);
        }
        if (token.isEmpty()
                || java.util.Objects.requireNonNullElse(held.homeserver(), "").isBlank()) {
            // No setup yet: nobody is in a room that has not been made, nor is its name known.
            return new Answer(null, List.of());
        }
        final Place place = place(settings, held, home);
        final String server = AdminRoom.server(place.adminId());
        final String alias = ProjectRoom.alias(options.project(), server);
        final JsonNode found =
                place.admin()
                        .find("/_matrix/client/v3/directory/room/" + MatrixClient.segment(alias));
        if (found == null) {
            return Members.answer(alias, options.project(), server, null, List.of());
        }
        final String room =
                ProjectRoom.ours(place.admin(), place.adminId(), alias, roomId(found, alias));
        return Members.answer(
                alias, options.project(), server, null, memberEvents(place.admin(), room));
    }

    private static Answer membersCentral(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home,
            final URI url,
            final String token,
            final String login)
            throws Failure {
        final MatrixClient nobody = client(url, "", settings);
        final MatrixClient asLogin = nobody.as(token);
        final String server = AdminRoom.server(loginId(nobody, asLogin, login));
        return membersIn(
                asLogin,
                server,
                options.project(),
                login,
                Objects.requireNonNull(settings.room()),
                "@porelo-relay-" + options.project() + "." + login + ":" + server);
    }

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
        checkCentralRoom(asLogin, configuredRoom, room, false);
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
