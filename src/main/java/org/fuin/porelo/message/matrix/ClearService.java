package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralLogin;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.membersElsewhereCentral;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.resolveCentralRoom;
import static org.fuin.porelo.message.matrix.Place.client;
import static org.fuin.porelo.message.matrix.Place.place;
import static org.fuin.porelo.message.matrix.PollPositions.forgetPosition;
import static org.fuin.porelo.message.matrix.PollPositions.pollWait;
import static org.fuin.porelo.message.matrix.ProjectAccounts.loginId;
import static org.fuin.porelo.message.matrix.RoomMembership.membersElsewhere;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * {@code clear}: what a project's conversation made, taken away: its tasks' and people's accounts,
 * its room and the poll position it kept, each said as removed or kept with why.
 */
final class ClearService {

    /**
     * What {@code clear --project} is asked: the project, and on a central homeserver the login.
     */
    record Request(String project, @Nullable String login) implements Lifecycle.Request {}

    /** What was taken away, and what was left with why, each in the order it was met. */
    record Answer(List<String> removed, List<ClearReport.Kept> kept) implements Lifecycle.Answer {}

    private final Held held;

    private final OwnHomeserver home;

    ClearService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    Answer answer(final Request request, final Settings settings) throws Failure {
        return clear(request, settings, held, home);
    }

    /**
     * The account's own homeserver taken away whole, with what the transport kept for it; its
     * accounts carry no login, so none is asked for.
     */
    Answer whole() throws Failure {
        return home.clear().answer();
    }

    /**
     * Everything the project's conversation had on the homeserver: each account in its room
     * deactivated, the room deleted with its alias, and the relay's poll position forgotten. What
     * could not go is said with why, and the rest still goes; run again, it finds less and says so.
     */
    private static Answer clear(
            final Request request,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        if (settings.homeserver() != null) {
            return clearCentral(request, settings, settings.homeserver(), held, home);
        }
        if (heldBehindTheGate(held)) {
            // Settings that name no homeserver: only conversations were made there.
            return clearCentral(
                    request,
                    settings,
                    Config.homeserver(Objects.requireNonNull(held.homeserver())),
                    held,
                    home);
        }
        final String project = request.project();
        final ClearReport report = new ClearReport();
        if (held.homeserver() == null || held.adminToken() == null) {
            report.kept(
                    "the project's room and accounts",
                    "Porelo passed no secrets from setup, so none were made");
            return report.answer();
        }
        final Place place;
        try {
            place = place(settings, held, home);
        } catch (final Failure failure) {
            report.kept(
                    "the project's room and accounts on " + held.homeserver(),
                    failure.getMessage());
            return report.answer();
        }
        final String server = AdminRoom.server(place.adminId());
        final String relay = "@porelo-relay-" + project + ":" + server;
        try {
            final AdminRoom adminRoom = AdminRoom.of(place.admin(), place.adminId());
            final JsonNode found =
                    place.admin()
                            .find(
                                    "/_matrix/client/v3/directory/room/"
                                            + MatrixClient.segment(
                                                    ProjectRoom.alias(project, server)));
            if (found != null) {
                // Somebody else's room under the project's alias is not Porelo's to empty: refused,
                // said in kept.
                final String room =
                        ProjectRoom.ours(
                                place.admin(),
                                place.adminId(),
                                ProjectRoom.alias(project, server),
                                found.path("room_id").asText());
                final Map<String, String> elsewhere = membersElsewhere(place.admin(), server, room);
                for (final JsonNode member :
                        place.admin()
                                .get(
                                        "/_matrix/client/v3/rooms/"
                                                + MatrixClient.segment(room)
                                                + "/members")
                                .path("chunk")) {
                    final String id = member.path("state_key").asText("");
                    final String membership = member.path("content").path("membership").asText("");
                    if (id.isEmpty()
                            || id.equals(place.adminId())
                            || !id.endsWith(":" + server)
                            || !("join".equals(membership) || "invite".equals(membership))) {
                        continue;
                    }
                    // One account per person on the homeserver: deactivated, it would lose every
                    // other project too.
                    final String other = elsewhere.get(id);
                    if (other != null) {
                        report.kept("the account " + id, "a member of " + other + " too");
                        continue;
                    }
                    try {
                        adminRoom.deactivate(id);
                        report.removed("the account " + id);
                    } catch (final Failure failure) {
                        report.kept("the account " + id, failure.getMessage());
                    }
                }
                adminRoom.deleteRoom(room);
                report.removed("the room " + ProjectRoom.alias(project, server));
            }
        } catch (final Failure failure) {
            report.kept("the room " + ProjectRoom.alias(project, server), failure.getMessage());
        }
        final Path stateDir;
        try {
            stateDir = home.stateDirectory();
        } catch (final Failure failure) {
            report.kept("the poll position of " + relay, failure.getMessage());
            return report.answer();
        }
        forgetPosition(
                stateDir,
                PositionStore.key(place.nobody().config(), relay),
                relay,
                report,
                pollWait());
        return report.answer();
    }

    /** Whether what Porelo holds was made behind a gate, as a conversation's always is. */
    private static boolean heldBehindTheGate(final Held held) {
        final String homeserver = held.homeserver();
        if (homeserver == null || homeserver.isBlank()) {
            return false;
        }
        try {
            return Settings.hosted(Config.homeserver(homeserver));
        } catch (final Failure notUsable) {
            // No gate's address: the project's own room is said to be kept, with why.
            return false;
        }
    }

    /**
     * Central {@code clear --project}: has this login's relay and tasks in the project's room that
     * are in no other room this login's account is in leave the room and log out every session,
     * each as itself with its derived password, and forgets the relay's poll position; leaves
     * {@code @porelo.<login>}, the room, people and other logins' accounts alone. The project's
     * conversations here are cleared the same way: each room stands with its content.
     */
    private static Answer clearCentral(
            final Request request,
            final Settings settings,
            final URI url,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String project = request.project();
        final String login = centralLogin(request.login(), held, home);
        final String secret =
                held.required(
                        Config.MACHINE_SECRET, "the account's secrets from setup are missing");
        final String adminToken =
                held.required(Config.ADMIN_TOKEN, "the account's secrets from setup are missing");
        final MatrixClient nobody = client(url, "", settings);
        final MatrixClient asLogin = nobody.as(adminToken);
        final ClearReport report = new ClearReport();
        final String loginId;
        try {
            loginId = loginId(nobody, asLogin, login);
        } catch (final Failure failure) {
            // A token the homeserver no longer knows: it let this login go, expelled or reset,
            // and nothing of it is left there to clear.
            if (!(failure.getCause() instanceof Failure refused
                    && refused.exitCode() == Exit.NOT_PERMITTED)) {
                throw failure;
            }
            report.kept(
                    "this login's accounts on " + Config.shown(url),
                    "the homeserver had let this login go already: " + refused.getMessage());
            return report.answer();
        }
        final String server = AdminRoom.server(loginId);
        final OwnAccounts own = new OwnAccounts(nobody, asLogin, login, server, secret);
        if (Settings.hosted(url)) {
            clearConversations(project, own, home, report);
        }
        final String configuredRoom = settings.room();
        if (configuredRoom == null) {
            return report.answer();
        }
        final String relay = "@porelo-relay-" + project + "." + login + ":" + server;
        try {
            final String room = resolveCentralRoom(asLogin, configuredRoom);
            takeOutOwn(own, room, report);
        } catch (final Failure failure) {
            if (failure.exitCode() == Exit.TEMPORARY) {
                throw failure;
            }
            report.kept("the room " + configuredRoom, failure.getMessage());
        }
        forget(nobody, relay, home, report);
        return report.answer();
    }

    /** One login's accounts on a central homeserver, and what signs them in. */
    private record OwnAccounts(
            MatrixClient nobody, MatrixClient asLogin, String login, String server, String secret) {

        /** Never the secret its passwords derive from. */
        @Override
        public String toString() {
            return "OwnAccounts[login=" + login + ", server=" + server + "]";
        }
    }

    /** This login's relay and tasks out of {@code room}, each as itself; nobody else's. */
    private static void takeOutOwn(
            final OwnAccounts own, final String room, final ClearReport report) throws Failure {
        final String suffix = ":" + own.server();
        final String loginSuffix = "." + own.login() + suffix;
        final Map<String, String> elsewhere = membersElsewhereCentral(own.asLogin(), room);
        for (final JsonNode member :
                own.asLogin()
                        .get("/_matrix/client/v3/rooms/" + MatrixClient.segment(room) + "/members")
                        .path("chunk")) {
            final String id = member.path("state_key").asText("");
            final String membership = member.path("content").path("membership").asText("");
            // Task and relay prefixes distinguish them from the person's own account.
            if (!id.startsWith("@porelo-")
                    || !id.endsWith(loginSuffix)
                    || !("join".equals(membership) || "invite".equals(membership))) {
                continue;
            }
            final String localpart = id.substring(1, id.length() - suffix.length());
            final String other = elsewhere.get(id);
            if (other != null) {
                report.kept("the account " + id, "a member of " + other + " too");
                continue;
            }
            try {
                Accounts.retire(
                        own.nobody(), localpart, Accounts.password(own.secret(), localpart), room);
                report.removed("the account " + id);
            } catch (final Failure failure) {
                if (failure.exitCode() == Exit.TEMPORARY) {
                    throw failure;
                }
                report.kept("the account " + id, failure.getMessage());
            }
        }
    }

    /**
     * This login's relay and tasks out of each of the project's conversations. No room goes: what
     * was said in it is archived nowhere, and its people stay and read it.
     */
    private static void clearConversations(
            final String project,
            final OwnAccounts own,
            final OwnHomeserver home,
            final ClearReport report)
            throws Failure {
        for (final ConversationService.Standing standing :
                ConversationService.standing(own.asLogin(), own.server(), project)) {
            takeOutOwn(own, standing.room(), report);
            final String relay =
                    "@" + standing.conversation().relay(own.login()) + ":" + own.server();
            forget(own.nobody(), relay, home, report);
            report.kept(
                    "the conversation " + standing.conversation().alias(own.server()),
                    "its content is archived nowhere; its people stay in it");
        }
    }

    private static void forget(
            final MatrixClient nobody,
            final String relay,
            final OwnHomeserver home,
            final ClearReport report)
            throws Failure {
        final Path stateDir;
        try {
            stateDir = home.stateDirectory();
        } catch (final Failure failure) {
            report.kept("the poll position of " + relay, failure.getMessage());
            return;
        }
        forgetPosition(
                stateDir, PositionStore.key(nobody.config(), relay), relay, report, pollWait());
    }
}
