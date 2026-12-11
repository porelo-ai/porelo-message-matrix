package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Provisioning.account;
import static org.fuin.porelo.message.matrix.Provisioning.displayName;
import static org.fuin.porelo.message.matrix.Provisioning.localPerson;
import static org.fuin.porelo.message.matrix.Provisioning.place;
import static org.fuin.porelo.message.matrix.RoomMembership.invited;
import static org.fuin.porelo.message.matrix.RoomMembership.joinRoom;
import static org.fuin.porelo.message.matrix.RoomMembership.membersElsewhere;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import org.jspecify.annotations.Nullable;

/** {@code join}: a person in the project's room, with an account of their own to sign in with. */
final class JoinService {

    /** What {@code join} is asked: whom, into which project, and how they sign in. */
    record Request(
            String project,
            String person,
            boolean reset,
            boolean token,
            @Nullable String display,
            @Nullable String login,
            boolean loopbackOnly)
            implements Lifecycle.Request {}

    /** Where a person signs in: the homeserver, and its port when it is this machine's loopback. */
    record Where(String homeserver, boolean loopback, int port) {

        static Where of(final URI url) {
            return new Where(url.toString(), Lifecycle.loopback(url), url.getPort());
        }
    }

    /** What Porelo keeps of a person's {@code join}. */
    sealed interface Answer extends Lifecycle.Answer {

        /** A token for the person's account, as {@code --token} asks; the token is a secret. */
        record Token(String user, String room, String accessToken) implements Answer {
            @Override
            public String toString() {
                return "Token[user=" + user + ", room=" + room + "]";
            }
        }

        /** A login with its password, shown to the person once; the password is a secret. */
        record Password(Where where, String user, String room, String password, String shown)
                implements Answer {
            @Override
            public String toString() {
                return "Password[where=" + where + ", user=" + user + ", room=" + room + "]";
            }
        }

        /** A person whose account another project's room has, invited and left as it is. */
        record Invited(Where where, String user, String room, String shown) implements Answer {}
    }

    private final Held held;

    private final OwnHomeserver home;

    JoinService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    Answer answer(final Request request, final Settings settings) throws Failure {
        return join(request, settings, held, home);
    }

    private static Answer join(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String person = localPerson(options.person(), settings);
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
            return invited(options.project(), place, person, id, room);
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
            return new Answer.Token(account.userId(), room, account.accessToken());
        }

        final Where where = Where.of(place.url());
        final String alias =
                ProjectRoom.alias(options.project(), AdminRoom.server(place.adminId()));
        return new Answer.Password(
                where,
                account.userId(),
                alias,
                password,
                "Matrix login for "
                        + person
                        + ": homeserver "
                        + place.url()
                        + (where.loopback()
                                ? " (on this machine's loopback - forward port "
                                        + where.port()
                                        + " to reach it)"
                                : "")
                        + ", user "
                        + account.userId()
                        + ", password "
                        + password
                        + ", room "
                        + alias
                        + ". The password is shown once.");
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
