package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.RoomMembership.membersElsewhere;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.SequencedMap;
import org.jspecify.annotations.Nullable;

/**
 * The accounts the lifecycle verbs make or take back for a project - its tasks, its relay and a
 * login's own account - and the secrets they hand Porelo for them. None reads the environment.
 */
final class ProjectAccounts {

    private ProjectAccounts() {}

    /** Keeps an account recognizable when setup recovers it or reuses its room. */
    static void displayName(
            final MatrixClient nobody, final Accounts.Session account, final String name)
            throws Failure {
        nobody.as(account.accessToken())
                .put(
                        "/_matrix/client/v3/profile/"
                                + MatrixClient.segment(account.userId())
                                + "/displayname",
                        MatrixClient.JSON.createObjectNode().put("displayname", name));
    }

    /**
     * Reuses {@code keptToken} when {@code /account/whoami} confirms it belongs to
     * {@code @<localpart>}, else registers {@code localpart} with its derived password or takes it
     * back with {@link Accounts#alone}.
     */
    static Accounts.Session derivedAccount(
            final MatrixClient nobody,
            final String localpart,
            final String secret,
            @Nullable final String keptToken,
            final String registrationToken)
            throws Failure {
        if (keptToken != null && !keptToken.isBlank()) {
            final MatrixClient.Answer whoami =
                    nobody.as(keptToken).exchange("GET", "/_matrix/client/v3/account/whoami", null);
            final String userId = whoami.body().path("user_id").asText("");
            if (whoami.status() == 200 && userId.startsWith("@" + localpart + ":")) {
                return new Accounts.Session(userId, keptToken);
            }
        }
        final String password = Accounts.password(secret, localpart);
        if (Accounts.available(nobody, localpart)) {
            return Accounts.register(nobody, localpart, password, registrationToken);
        }
        try {
            return Accounts.alone(nobody, localpart, password);
        } catch (final Failure failure) {
            if (failure.exitCode() == Exit.NOT_PERMITTED) {
                throw new Failure(
                        Exit.CONFIG,
                        "the account @"
                                + localpart
                                + " exists on "
                                + nobody.config().homeserver()
                                + " with another password",
                        failure);
            }
            throw failure;
        }
    }

    /** A central account's poll and send take only a login's own account for a person. */
    static SequencedMap<String, String> central(
            final SequencedMap<String, String> secrets, final String login) {
        secrets.put(Config.LOGIN, login);
        return secrets;
    }

    /** The id of the login's own account, as the token Porelo holds for it answers it. */
    static String loginId(final MatrixClient nobody, final MatrixClient asLogin, final String login)
            throws Failure {
        final String id;
        try {
            id = Accounts.whoami(asLogin);
        } catch (final Failure failure) {
            if (failure.exitCode() == Exit.TEMPORARY) {
                // Not reached, or busy: not a token that is wrong, and worth trying again.
                throw failure;
            }
            throw new Failure(
                    Exit.CONFIG,
                    "the login's token Porelo holds is not valid on "
                            + nobody.config().homeserver()
                            + ": "
                            + failure.getMessage(),
                    failure);
        }
        final String prefix = "@" + Administrator.ADMIN + "." + login + ":";
        if (!id.startsWith(prefix) || id.length() == prefix.length()) {
            throw new Failure(
                    Exit.CONFIG,
                    "the login's token Porelo holds is for "
                            + id
                            + ", not @"
                            + Administrator.ADMIN
                            + "."
                            + login);
        }
        return id;
    }

    /**
     * Refuses a task account another project's room has: two projects whose names run together give
     * two tasks one name, and enrolling or retiring it here would take that task's account from it.
     */
    static void refuseAnotherProjects(final Place place, final String project, final String task)
            throws Failure {
        final String server = AdminRoom.server(place.adminId());
        // A project cleared already has no room; then every project's room is another's.
        final JsonNode own =
                place.admin()
                        .find(
                                "/_matrix/client/v3/directory/room/"
                                        + MatrixClient.segment(ProjectRoom.alias(project, server)));
        final String other =
                membersElsewhere(
                                place.admin(),
                                server,
                                own == null ? "" : own.path("room_id").asText(""))
                        .get("@" + task + ":" + server);
        if (other != null) {
            throw new Failure(
                    Exit.CONFIG,
                    "@"
                            + task
                            + ":"
                            + server
                            + " is a task of "
                            + other
                            + ", not of project "
                            + project
                            + ": two projects give one task name, and it is left as it is");
        }
    }

    /**
     * An account for {@code localpart}, a task or the relay of {@code project}: the one whose token
     * Porelo holds, a new one, or - when it exists and its token is gone - the same one with a
     * fresh password, used once to log in. Any other account is refused before the homeserver is
     * asked anything, since taking one back resets its password.
     */
    static Accounts.Session account(
            final MatrixClient nobody,
            final MatrixClient admin,
            final String adminId,
            final String project,
            final String localpart,
            @Nullable final String token,
            final String registrationToken)
            throws Failure {
        final String id = "@" + localpart + ":" + AdminRoom.server(adminId);
        refuseNeitherTaskNorRelay(adminId, project, localpart, id);
        if (token != null && !token.isBlank()) {
            final MatrixClient.Answer answer =
                    nobody.as(token).exchange("GET", "/_matrix/client/v3/account/whoami", null);
            if (answer.status() == 200 && id.equals(answer.body().path("user_id").asText())) {
                return new Accounts.Session(id, token);
            }
        }
        final String password = Accounts.password();
        if (Accounts.available(nobody, localpart)) {
            return Accounts.register(nobody, localpart, password, registrationToken);
        }
        AdminRoom.of(admin, adminId).setPassword(id, password);
        // Whoever held its lost token - a copy restored here holds every token it had - holds
        // nothing now.
        return Accounts.alone(nobody, localpart, password);
    }

    /**
     * Refuses the administrator's own account, a login's, and any that is neither a task nor the
     * relay of {@code project}: a person's account or another project's is never taken back here.
     */
    private static void refuseNeitherTaskNorRelay(
            final String adminId, final String project, final String localpart, final String id)
            throws Failure {
        if (id.equals(adminId)
                || Administrator.ADMIN.equals(localpart)
                || localpart.startsWith(Administrator.ADMIN + ".")) {
            throw new Failure(
                    Exit.NOT_PERMITTED,
                    id + " is the administrator's own account, never made or taken back here");
        }
        if (!Members.task(localpart, project) && !localpart.equals("porelo-relay-" + project)) {
            throw new Failure(
                    Exit.NOT_PERMITTED,
                    id
                            + " is neither a task nor the relay of project "
                            + project
                            + ", and is never made or taken back here");
        }
    }
}
