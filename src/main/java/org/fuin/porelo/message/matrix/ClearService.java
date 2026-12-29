package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.LoginRooms.login;
import static org.fuin.porelo.message.matrix.LoginRooms.membersElsewhere;
import static org.fuin.porelo.message.matrix.Place.client;
import static org.fuin.porelo.message.matrix.PollPositions.forgetPosition;
import static org.fuin.porelo.message.matrix.PollPositions.pollWait;
import static org.fuin.porelo.message.matrix.ProjectAccounts.loginId;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * {@code clear --project}: this login's relays and tasks taken out of the project's conversations
 * on this machine's homeserver, and the poll positions they kept, each said as removed or kept with
 * why.
 */
final class ClearService {

    /** What {@code clear --project} is asked: the project, and for its conversations the login. */
    record Request(String project, @Nullable String login) implements Lifecycle.Request {}

    /** What was taken away, and what was left with why, each in the order it was met. */
    record Answer(List<String> removed, List<ClearReport.Kept> kept) implements Lifecycle.Answer {}

    private final Held held;

    private final StateDirectory home;

    ClearService(final Held held, final StateDirectory home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    Answer answer(final Request request, final Settings settings) throws Failure {
        if (settings.homeserver() != null) {
            return clearConversations(request, settings.homeserver(), held, home);
        }
        if (heldBehindTheGate(held)) {
            // Settings that name no homeserver: the conversations were made where setup reached.
            return clearConversations(
                    request,
                    Config.homeserver(Objects.requireNonNull(held.homeserver())),
                    held,
                    home);
        }
        final ClearReport report = new ClearReport();
        report.kept(
                "the project's conversations",
                held.homeserver() == null
                        ? "Porelo passed no secrets from setup, so none were made"
                        : "what setup kept names no homeserver behind this machine's gate");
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
            // No gate's address: said to be kept, with why.
            return false;
        }
    }

    /**
     * {@code clear --project} behind the machine's gate: has this login's relays and tasks in the
     * project's conversations leave them and log out every session, each as itself with its derived
     * password; leaves {@code @porelo.<login>}, the rooms with their content, people and other
     * logins' accounts alone.
     */
    private static Answer clearConversations(
            final Request request, final URI url, final Held held, final StateDirectory home)
            throws Failure {
        final String project = request.project();
        if (held.adminToken() == null && held.machineSecret() != null) {
            // The first setup never learned whether its account was made, and made nothing more.
            final ClearReport none = new ClearReport();
            none.kept(
                    "the project's conversations",
                    "setup ended before the login's account was known, so none were made");
            return none.answer();
        }
        final String login = login(request.login(), held);
        final String secret =
                held.required(
                        Config.MACHINE_SECRET, "the account's secrets from setup are missing");
        final String adminToken =
                held.required(Config.ADMIN_TOKEN, "the account's secrets from setup are missing");
        final MatrixClient nobody = client(url);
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
        takeOutOfConversations(project, own, home, report);
        return report.answer();
    }

    /** One login's accounts behind the machine's gate, and what signs them in. */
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
        final Map<String, String> elsewhere = membersElsewhere(own.asLogin(), room);
        for (final JsonNode member :
                own.asLogin().get(Ask.of(MatrixRoutes.MEMBERS, room)).path("chunk")) {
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
                        own.nobody(),
                        localpart,
                        Accounts.password(own.secret(), localpart),
                        null,
                        room);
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
    private static void takeOutOfConversations(
            final String project,
            final OwnAccounts own,
            final StateDirectory home,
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
            final StateDirectory home,
            final ClearReport report)
            throws Failure {
        final Path stateDir;
        try {
            stateDir = home.path();
        } catch (final Failure failure) {
            report.kept("the poll position of " + relay, failure.getMessage());
            return;
        }
        forgetPosition(
                stateDir, PositionStore.key(nobody.config(), relay), relay, report, pollWait());
    }
}
