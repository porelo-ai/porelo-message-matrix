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
import java.util.ArrayList;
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
            if (!(failure.getCause() instanceof Failure refused
                    && refused.exitCode() == Exit.NOT_PERMITTED)) {
                throw failure;
            }
            // The token alone may have ended, while those of the login's tasks and relays work on.
            final Accounts.Session again = signInAgain(nobody, asLogin, login, secret);
            if (again == null) {
                report.kept(
                        "this login's accounts on " + Config.shown(url),
                        "the homeserver had let this login go already: " + refused.getMessage());
                return report.answer();
            }
            final MatrixClient passing = nobody.as(again.accessToken());
            try {
                takeOutOfConversations(
                        project, own(nobody, passing, login, again.userId(), secret), home, report);
            } catch (final Failure left) {
                try {
                    Accounts.logout(passing);
                } catch (final Failure ending) {
                    left.addSuppressed(ending);
                }
                throw left;
            }
            Accounts.logout(passing);
            return report.answer();
        }
        takeOutOfConversations(project, own(nobody, asLogin, login, loginId, secret), home, report);
        return report.answer();
    }

    private static OwnAccounts own(
            final MatrixClient nobody,
            final MatrixClient asLogin,
            final String login,
            final String loginId,
            final String secret) {
        return new OwnAccounts(nobody, asLogin, login, AdminRoom.server(loginId), secret);
    }

    /**
     * A session of the login's own account, whose kept token was refused, signed in with its
     * password; null when the homeserver let the login go: its gate says it is expelled, or nobody
     * has the name. Refused by the gate for another reason, its accounts stand. The session is one
     * more beside the others, since another project's setup may have made one just now.
     */
    private static Accounts.@Nullable Session signInAgain(
            final MatrixClient nobody,
            final MatrixClient asLogin,
            final String login,
            final String secret)
            throws Failure {
        final MatrixClient.Answer whoami = asLogin.exchange(Ask.of(MatrixRoutes.WHOAMI), null);
        if (GateService.EXPELLED.equals(whoami.errcode())
                && login.equals(whoami.body().path("login").asText())) {
            return null;
        }
        if (whoami.status() == 403) {
            throw new Failure(
                    Exit.CONFIG,
                    "the gate refuses the login "
                            + login
                            + " and does not say it is expelled, so its tasks and relays are left"
                            + " in their conversations, their tokens valid: "
                            + whoami.refusal());
        }
        if (!ProjectAccounts.unknownToken(whoami)) {
            throw Accounts.refused("asking whose token is kept for the login " + login, whoami);
        }
        final String localpart = Administrator.ADMIN + "." + login;
        if (Accounts.available(nobody, localpart)) {
            return null;
        }
        try {
            return Accounts.login(nobody, localpart, Accounts.password(secret, localpart));
        } catch (final Failure failure) {
            if (failure.exitCode() != Exit.NOT_PERMITTED) {
                throw failure;
            }
            throw new Failure(
                    Exit.CONFIG,
                    "the token of @"
                            + localpart
                            + " has ended and its password is refused, so the login's tasks and"
                            + " relays are left in their conversations, their tokens valid: "
                            + failure.getMessage(),
                    failure);
        }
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

    /**
     * This login's relay and tasks out of {@code room}, each as itself; nobody else's. Answers
     * those that could not be taken out, with why.
     */
    private static List<String> takeOutOwn(
            final OwnAccounts own, final String room, final ClearReport report) throws Failure {
        final List<String> left = new ArrayList<>();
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
                left.add(id + " (" + failure.getMessage() + ")");
            }
        }
        return left;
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
        final List<String> left = new ArrayList<>();
        for (final ConversationService.Standing standing :
                ConversationService.standing(own.asLogin(), own.server(), project)) {
            left.addAll(takeOutOwn(own, standing.room(), report));
            final String relay =
                    "@" + standing.conversation().relay(own.login()) + ":" + own.server();
            forget(own.nobody(), relay, home, report);
            report.kept(
                    "the conversation " + standing.conversation().alias(own.server()),
                    "its content is archived nowhere; its people stay in it");
        }
        if (!left.isEmpty()) {
            throw new Failure(
                    Exit.CONFIG,
                    "could not be taken out, so their tokens may still be valid: "
                            + String.join(", ", left));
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
