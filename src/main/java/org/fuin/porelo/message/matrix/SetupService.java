package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralLogin;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.checkCentralRoom;
import static org.fuin.porelo.message.matrix.Place.client;
import static org.fuin.porelo.message.matrix.Place.elsewhereToken;
import static org.fuin.porelo.message.matrix.Place.roomId;
import static org.fuin.porelo.message.matrix.PollPositions.forgetPosition;
import static org.fuin.porelo.message.matrix.PollPositions.pollWait;
import static org.fuin.porelo.message.matrix.ProjectAccounts.account;
import static org.fuin.porelo.message.matrix.ProjectAccounts.central;
import static org.fuin.porelo.message.matrix.ProjectAccounts.derivedAccount;
import static org.fuin.porelo.message.matrix.ProjectAccounts.displayName;
import static org.fuin.porelo.message.matrix.RoomMembership.invited;
import static org.fuin.porelo.message.matrix.RoomMembership.joinRoom;
import static org.fuin.porelo.message.matrix.RoomMembership.joined;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.SequencedMap;
import org.jspecify.annotations.Nullable;

/**
 * {@code setup}: what a project's conversation needs on its homeserver, the account's own or one
 * elsewhere: the administrator, the project's room and its relay; on a central homeserver, this
 * login's account, admitted once a person invited it.
 */
final class SetupService {

    /** What {@code setup} is asked: the project, and on a central homeserver the login. */
    record Request(String project, @Nullable String login, boolean loopbackOnly)
            implements Lifecycle.Request {}

    /**
     * A central login's account as Porelo keeps it: its token and the secret its accounts'
     * passwords derive from, both secrets, and the login's name.
     */
    record CentralAccount(String adminToken, String machineSecret, String login) {
        @Override
        public String toString() {
            return "CentralAccount[login=" + login + "]";
        }
    }

    /** What Porelo keeps of a project's {@code setup}. */
    sealed interface Answer extends Lifecycle.Answer {

        /**
         * On the account's own homeserver: the administrator's token, the relay's secrets, the room
         * and what the project reaches. The token and the secrets are never shown.
         */
        record Local(
                String adminToken,
                SequencedMap<String, String> secrets,
                String conversation,
                String reaches)
                implements Answer {
            @Override
            public String toString() {
                return "Local[conversation=" + conversation + ", reaches=" + reaches + "]";
            }
        }

        /** On a central homeserver, in the project's room: as {@link Local}, with the login. */
        record Admitted(
                CentralAccount account,
                SequencedMap<String, String> secrets,
                String conversation,
                String reaches,
                String login)
                implements Answer {
            @Override
            public String toString() {
                return "Admitted[login="
                        + login
                        + ", conversation="
                        + conversation
                        + ", reaches="
                        + reaches
                        + "]";
            }
        }

        /** On a central homeserver, not yet let into the room: whom a person lets in, and where. */
        record NotAdmitted(CentralAccount account, String login, String address, String room)
                implements Answer {}
    }

    private final Held held;

    private final OwnHomeserver home;

    SetupService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    Answer answer(final Request request, final Settings settings) throws Failure {
        return setup(request, settings, held, home);
    }

    private static Answer setup(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        if (settings.homeserver() != null) {
            return setupCentral(options, settings, held, home);
        }
        final LocalHomeserver.Running local = home.ensure();
        final URI url = local.url();
        final String reaches = "127.0.0.1:" + local.port();
        final String registrationToken = local.registrationToken();
        final MatrixClient nobody = client(url, "", settings);

        final Accounts.Session admin =
                Administrator.session(
                        nobody, held.adminToken(), registrationToken, home.retaking(nobody));
        displayName(nobody, admin, "Porelo (administrator)");
        final MatrixClient asAdmin = nobody.as(admin.accessToken());
        AdminRoom.of(asAdmin, admin.userId());
        final String server = AdminRoom.server(admin.userId());
        final String room = ProjectRoom.room(asAdmin, admin.userId(), options.project(), server);

        final Accounts.Session relay =
                account(
                        nobody,
                        asAdmin,
                        admin.userId(),
                        options.project(),
                        "porelo-relay-" + options.project(),
                        held.accessToken(),
                        registrationToken);
        displayName(nobody, relay, "Porelo (delivery)");
        joinRoom(asAdmin, room, relay, nobody);

        return new Answer.Local(
                admin.accessToken(), settings.environment(url, relay.accessToken()), room, reaches);
    }

    /**
     * Central {@code setup}: registers (or logs in as) this login's provisioning account {@code
     * @porelo.<login>} with its derived password. On the first setup it joins only a room its
     * name was invited into already, and answers not yet admitted on anything else, so the account
     * is kept before anything can fail; on later setups it joins the room named in the settings,
     * checks that it is invite-only and forbids guests, and admits this login's relay.
     */
    private static Answer setupCentral(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String login = centralLogin(options.login(), held, home);
        final URI url = Objects.requireNonNull(settings.homeserver());
        final String configuredRoom = Objects.requireNonNull(settings.room());
        final String registrationToken = elsewhereToken(settings, held);
        final String keptSecret = held.machineSecret();
        final String secret =
                keptSecret != null && !keptSecret.isBlank() ? keptSecret : Accounts.secret();
        final MatrixClient nobody = client(url, "", settings);
        final Accounts.Session loginAccount =
                loginAccount(nobody, login, secret, held.adminToken(), registrationToken);
        final MatrixClient asLogin = nobody.as(loginAccount.accessToken());

        final CentralAccount centralAccount =
                new CentralAccount(loginAccount.accessToken(), secret, login);

        // A login just registered joins only where its name was invited before it existed.
        // Whatever fails then, its generated secret must reach Porelo, or the account is lost to
        // it: so it answers not yet admitted, and the next setup, with the secret kept, joins or
        // refuses the room in words.
        if (keptSecret == null || keptSecret.isBlank()) {
            try {
                return invited(asLogin, configuredRoom)
                        ? admitted(
                                options,
                                settings,
                                held,
                                home,
                                centralAccount,
                                nobody,
                                asLogin,
                                loginAccount,
                                secret,
                                registrationToken,
                                false)
                        : notAdmitted(centralAccount, login, loginAccount, configuredRoom);
            } catch (final Failure failure) {
                return notAdmitted(centralAccount, login, loginAccount, configuredRoom);
            }
        }
        return admitted(
                options,
                settings,
                held,
                home,
                centralAccount,
                nobody,
                asLogin,
                loginAccount,
                secret,
                registrationToken,
                true);
    }

    /**
     * Joins the room named in the settings, checks that it is invite-only and forbids guests, and
     * admits this login's relay; not yet invited, it answers not yet admitted. A room found wrong
     * is left when {@code leaveWhenWrong} is true.
     */
    private static Answer admitted(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home,
            final CentralAccount centralAccount,
            final MatrixClient nobody,
            final MatrixClient asLogin,
            final Accounts.Session loginAccount,
            final String secret,
            final String registrationToken,
            final boolean leaveWhenWrong)
            throws Failure {
        final String login = centralLogin(options.login(), held, home);
        final String configuredRoom = Objects.requireNonNull(settings.room());
        final String room = joinCentralRoom(asLogin, configuredRoom);
        if (room == null) {
            return notAdmitted(centralAccount, login, loginAccount, configuredRoom);
        }
        checkCentralRoom(asLogin, configuredRoom, room, leaveWhenWrong);
        return admittedIn(
                options,
                settings,
                held,
                home,
                centralAccount,
                nobody,
                asLogin,
                loginAccount,
                secret,
                registrationToken,
                room);
    }

    /** In the project's room: this login's relay admitted, and the room answered. */
    private static Answer admittedIn(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home,
            final CentralAccount centralAccount,
            final MatrixClient nobody,
            final MatrixClient asLogin,
            final Accounts.Session loginAccount,
            final String secret,
            final String registrationToken,
            final String room)
            throws Failure {
        final String login = centralLogin(options.login(), held, home);
        final URI url = Objects.requireNonNull(settings.homeserver());
        displayName(nobody, loginAccount, "Porelo (administrator)");

        final Accounts.Session relay =
                derivedAccount(
                        nobody,
                        "porelo-relay-" + options.project() + "." + login,
                        secret,
                        held.accessToken(),
                        registrationToken);
        displayName(nobody, relay, "Porelo (delivery)");
        joinRoom(asLogin, room, relay, nobody);
        forgetAPositionFromRoomsLeft(held, home, nobody, relay);

        return new Answer.Admitted(
                centralAccount,
                central(settings.environment(url, relay.accessToken()), login),
                room,
                reaches(url),
                login);
    }

    /**
     * A relay admitted again whose position lies only in rooms it has left, as when a deleted room
     * was replaced: {@code poll} would refuse that position for good, and the rooms it is in are
     * read from their start. A relay still in one of those rooms goes on from its position.
     */
    private static void forgetAPositionFromRoomsLeft(
            final Held held,
            final OwnHomeserver home,
            final MatrixClient nobody,
            final Accounts.Session relay)
            throws Failure {
        final List<String> joined = new ArrayList<>();
        nobody.as(relay.accessToken())
                .get("/_matrix/client/v3/joined_rooms")
                .path("joined_rooms")
                .forEach(room -> joined.add(room.asText()));
        final ClearReport report = new ClearReport();
        forgetPosition(
                home.stateDirectory(),
                PositionStore.key(nobody.config(), relay.userId()),
                relay.userId(),
                report,
                pollWait(),
                position -> position.takenOnlyInRoomsOutside(joined));
        final List<ClearReport.Kept> kept = report.answer().kept();
        if (!kept.isEmpty()) {
            throw new Failure(Exit.TEMPORARY, "setup again: " + kept.getFirst().why());
        }
    }

    /** The socket's path, or host and port with the scheme's own port where the URL names none. */
    private static String reaches(final URI url) {
        if ("unix".equals(url.getScheme())) {
            return url.getPath();
        }
        return url.getHost()
                + ":"
                + (url.getPort() >= 0 ? url.getPort() : "https".equals(url.getScheme()) ? 443 : 80);
    }

    /**
     * This person's provisioning account {@code @porelo.<login>}, registered or taken back through
     * {@link #derivedAccount}.
     */
    private static Accounts.Session loginAccount(
            final MatrixClient nobody,
            final String login,
            final String secret,
            @Nullable final String keptToken,
            final String registrationToken)
            throws Failure {
        return derivedAccount(
                nobody, Administrator.ADMIN + "." + login, secret, keptToken, registrationToken);
    }

    /**
     * Not yet in the project's room: the account a person lets in, and the room, so Porelo can name
     * both, as its contract has a transport on a shared server answer.
     */
    private static Answer notAdmitted(
            final CentralAccount centralAccount,
            final String login,
            final Accounts.Session loginAccount,
            final String configuredRoom) {
        return new Answer.NotAdmitted(centralAccount, login, loginAccount.userId(), configuredRoom);
    }

    /**
     * Resolves {@code configuredRoom} if it is an alias and attempts to join it; returns {@code
     * null} when the alias does not resolve or the login's account is not invited yet.
     */
    private static @Nullable String joinCentralRoom(
            final MatrixClient asLogin, final String configuredRoom) throws Failure {
        final String roomId;
        if (configuredRoom.startsWith("#")) {
            final JsonNode found =
                    asLogin.find(
                            "/_matrix/client/v3/directory/room/"
                                    + MatrixClient.segment(configuredRoom));
            if (found == null) {
                return null;
            }
            roomId = found.path("room_id").asText("");
        } else {
            roomId = configuredRoom;
        }
        final MatrixClient.Answer join =
                asLogin.exchange(
                        "POST",
                        "/_matrix/client/v3/join/" + MatrixClient.segment(roomId),
                        MatrixClient.JSON.createObjectNode());
        if (join.status() == 200) {
            return roomId;
        }
        if ("M_FORBIDDEN".equals(join.errcode()) || join.status() == 403 || join.status() == 404) {
            return null;
        }
        throw new Failure(
                join.status() == 429 || join.status() >= 500 ? Exit.TEMPORARY : Exit.PROTOCOL,
                "joining " + configuredRoom + " answered " + join.status() + " " + join.errcode());
    }
}
