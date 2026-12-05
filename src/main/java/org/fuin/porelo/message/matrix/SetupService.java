package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralLogin;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.checkCentralRoom;
import static org.fuin.porelo.message.matrix.PollPositions.forgetPosition;
import static org.fuin.porelo.message.matrix.PollPositions.pollWait;
import static org.fuin.porelo.message.matrix.Provisioning.account;
import static org.fuin.porelo.message.matrix.Provisioning.central;
import static org.fuin.porelo.message.matrix.Provisioning.client;
import static org.fuin.porelo.message.matrix.Provisioning.derivedAccount;
import static org.fuin.porelo.message.matrix.Provisioning.displayName;
import static org.fuin.porelo.message.matrix.Provisioning.elsewhereToken;
import static org.fuin.porelo.message.matrix.Provisioning.put;
import static org.fuin.porelo.message.matrix.Provisioning.roomId;
import static org.fuin.porelo.message.matrix.RoomMembership.invited;
import static org.fuin.porelo.message.matrix.RoomMembership.joinRoom;
import static org.fuin.porelo.message.matrix.RoomMembership.joined;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * {@code setup}: what a project's conversation needs on its homeserver, the account's own or one
 * elsewhere: the administrator, the project's room and its relay; on a central homeserver, this
 * login's account, admitted once a person invited it.
 */
final class SetupService {

    private final Held held;

    private final OwnHomeserver home;

    SetupService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    ObjectNode answer(final LifecycleRequest options, final Settings settings) throws Failure {
        return setup(options, settings, held, home);
    }

    private static ObjectNode setup(
            final LifecycleRequest options,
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
                        "porelo-relay-" + options.project(),
                        held.accessToken(),
                        registrationToken);
        displayName(nobody, relay, "Porelo (delivery)");
        joinRoom(asAdmin, room, relay, nobody);

        final ObjectNode answer = MatrixClient.JSON.createObjectNode();
        answer.putObject("account").put(Config.ADMIN_TOKEN, admin.accessToken());
        put(answer.putObject("secrets"), settings.environment(url, relay.accessToken()));
        answer.put("conversation", room);
        answer.putArray("reaches").add(reaches);
        return answer;
    }

    /**
     * Central {@code setup}: registers (or logs in as) this login's provisioning account {@code
     * @porelo.<login>} with its derived password. On the first setup it joins only a room its
     * name was invited into already, and answers not yet admitted on anything else, so the account
     * is kept before anything can fail; on later setups it joins the room named in the settings,
     * checks that it is invite-only and forbids guests, and admits this login's relay.
     */
    private static ObjectNode setupCentral(
            final LifecycleRequest options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String login = centralLogin(options, held, home);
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

        final ObjectNode answer = MatrixClient.JSON.createObjectNode();
        answer.putObject("account")
                .put(Config.ADMIN_TOKEN, loginAccount.accessToken())
                .put(Config.MACHINE_SECRET, secret)
                .put(Config.LOGIN, login);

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
                                answer,
                                nobody,
                                asLogin,
                                loginAccount,
                                secret,
                                registrationToken,
                                false)
                        : notAdmitted(answer, login, loginAccount, configuredRoom);
            } catch (final Failure failure) {
                return notAdmitted(answer, login, loginAccount, configuredRoom);
            }
        }
        return admitted(
                options,
                settings,
                held,
                home,
                answer,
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
    private static ObjectNode admitted(
            final LifecycleRequest options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home,
            final ObjectNode answer,
            final MatrixClient nobody,
            final MatrixClient asLogin,
            final Accounts.Session loginAccount,
            final String secret,
            final String registrationToken,
            final boolean leaveWhenWrong)
            throws Failure {
        final String login = centralLogin(options, held, home);
        final String configuredRoom = Objects.requireNonNull(settings.room());
        final String room = joinCentralRoom(asLogin, configuredRoom);
        if (room == null) {
            return notAdmitted(answer, login, loginAccount, configuredRoom);
        }
        checkCentralRoom(asLogin, configuredRoom, room, leaveWhenWrong);
        return admittedIn(
                options,
                settings,
                held,
                home,
                answer,
                nobody,
                asLogin,
                loginAccount,
                secret,
                registrationToken,
                room);
    }

    /** In the project's room: this login's relay admitted, and the room answered. */
    private static ObjectNode admittedIn(
            final LifecycleRequest options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home,
            final ObjectNode answer,
            final MatrixClient nobody,
            final MatrixClient asLogin,
            final Accounts.Session loginAccount,
            final String secret,
            final String registrationToken,
            final String room)
            throws Failure {
        final String login = centralLogin(options, held, home);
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

        put(
                answer.putObject("secrets"),
                central(settings.environment(url, relay.accessToken()), login));
        answer.put("conversation", room);
        answer.putArray("reaches").add(reaches(url));
        answer.put("login", login);
        answer.put("admitted", true);
        return answer;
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
        final JsonNode kept = report.answer().path("kept");
        if (!kept.isEmpty()) {
            throw new Failure(Exit.TEMPORARY, "setup again: " + kept.get(0).path("why").asText());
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
    private static ObjectNode notAdmitted(
            final ObjectNode answer,
            final String login,
            final Accounts.Session loginAccount,
            final String configuredRoom) {
        answer.put("login", login);
        answer.put("address", loginAccount.userId());
        answer.put("room", configuredRoom);
        answer.put("admitted", false);
        return answer;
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
