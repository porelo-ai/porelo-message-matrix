package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.PollPositions.forgetPosition;
import static org.fuin.porelo.message.matrix.PollPositions.pollWait;
import static org.fuin.porelo.message.matrix.ProjectAccounts.derivedAccount;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.SequencedMap;
import org.jspecify.annotations.Nullable;

/**
 * What {@code setup --conversation} answers and the pieces it shares: this login's account on the
 * machine's homeserver, admitted once a person let it in.
 */
final class SetupService {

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
         * In a conversation's room: this login's account, the relay's secrets, the room, what the
         * project reaches and the login. The account and the secrets are never shown.
         */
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

        /**
         * Not yet let into a conversation's room: whom a person lets in, and where; {@code refused}
         * says why where the room is somebody else's, which no later setup changes.
         */
        record NotAdmitted(
                LoginAccount account,
                String login,
                @Nullable String address,
                @Nullable String room,
                @Nullable String refused)
                implements Answer {}
    }

    private SetupService() {}

    /**
     * A relay admitted again whose position lies only in rooms it has left, as when a deleted room
     * was replaced: {@code poll} would refuse that position for good, and the rooms it is in are
     * read from their start. A relay still in one of those rooms goes on from its position.
     */
    static void forgetAPositionFromRoomsLeft(
            final StateDirectory home, final MatrixClient nobody, final Accounts.Session relay)
            throws Failure {
        final List<String> joined = new ArrayList<>();
        nobody.as(relay.accessToken())
                .get(Ask.of(MatrixRoutes.JOINED_ROOMS))
                .path("joined_rooms")
                .forEach(room -> joined.add(room.asText()));
        final ClearReport report = new ClearReport();
        forgetPosition(
                home.path(),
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
            @Nullable final String keptToken)
            throws Failure {
        return derivedAccount(nobody, Administrator.ADMIN + "." + login, secret, keptToken);
    }
}
