package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Place.client;
import static org.fuin.porelo.message.matrix.PollPositions.forgetPosition;
import static org.fuin.porelo.message.matrix.PollPositions.pollWait;
import static org.fuin.porelo.message.matrix.ProjectAccounts.account;
import static org.fuin.porelo.message.matrix.ProjectAccounts.derivedAccount;
import static org.fuin.porelo.message.matrix.ProjectAccounts.displayName;
import static org.fuin.porelo.message.matrix.RoomMembership.joinRoom;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.SequencedMap;
import org.jspecify.annotations.Nullable;

/**
 * {@code setup}: what a project's conversation needs on the account's own homeserver: the
 * administrator, the project's room and its relay. A conversation behind the machine's gate answers
 * with this login's account, admitted once a person let it in.
 */
final class SetupService {

    /**
     * What {@code setup} is asked: the project, and a login, checked by its rule but unused here.
     */
    record Request(String project, @Nullable String login, boolean loopbackOnly)
            implements Lifecycle.Request {}

    /**
     * A login's account as Porelo keeps it: its token and the secret its accounts' passwords derive
     * from, both secrets, and the login's name.
     */
    record LoginAccount(String adminToken, String machineSecret, String login) {
        @Override
        public String toString() {
            return "LoginAccount[login=" + login + "]";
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

        /** In a conversation's room: as {@link Local}, with the login. */
        record Admitted(
                LoginAccount account,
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

        /** Not yet let into a conversation's room: whom a person lets in, and where. */
        record NotAdmitted(LoginAccount account, String login, String address, String room)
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
        final String kept = held.homeserver();
        if (kept != null && !kept.isBlank()) {
            Place.notTheGate(Config.homeserver(kept));
        }
        final LocalHomeserver.Running local = home.ensure();
        final URI url = local.url();
        final String reaches = "127.0.0.1:" + local.port();
        final String registrationToken = local.registrationToken();
        final MatrixClient nobody = client(url, "");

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
     * A relay admitted again whose position lies only in rooms it has left, as when a deleted room
     * was replaced: {@code poll} would refuse that position for good, and the rooms it is in are
     * read from their start. A relay still in one of those rooms goes on from its position.
     */
    static void forgetAPositionFromRoomsLeft(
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

    /** The socket's path, or host and port, port 80 where the URL names none. */
    static String reaches(final URI url) {
        if ("unix".equals(url.getScheme())) {
            return url.getPath();
        }
        return url.getHost() + ":" + (url.getPort() >= 0 ? url.getPort() : 80);
    }

    /**
     * This person's provisioning account {@code @porelo.<login>}, registered or taken back through
     * {@link #derivedAccount}.
     */
    static Accounts.Session loginAccount(
            final MatrixClient nobody,
            final String login,
            final String secret,
            @Nullable final String keptToken,
            final String registrationToken)
            throws Failure {
        return derivedAccount(
                nobody, Administrator.ADMIN + "." + login, secret, keptToken, registrationToken);
    }
}
