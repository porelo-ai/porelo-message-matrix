package org.fuin.porelo.message.matrix;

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
                        Ask.of(MatrixRoutes.SET_DISPLAY_NAME, account.userId()),
                        MatrixClient.JSON.createObjectNode().put("displayname", name));
    }

    /**
     * Reuses {@code keptToken} when {@code /account/whoami} confirms it belongs to
     * {@code @<localpart>}. When the homeserver no longer knows the token, or knows it as another
     * account's, registers {@code localpart} with its derived password or takes it back with {@link
     * Accounts#renew}; any other refusal is a failure that leaves every session as it is.
     */
    static Accounts.Session derivedAccount(
            final MatrixClient nobody,
            final String localpart,
            final String secret,
            @Nullable final String keptToken)
            throws Failure {
        final Accounts.Session kept = kept(nobody, localpart, keptToken);
        if (kept != null) {
            return kept;
        }
        final String password = Accounts.password(secret, localpart);
        if (Accounts.available(nobody, localpart)) {
            // The gate registers a login's account without a token.
            return Accounts.register(nobody, localpart, password, "");
        }
        try {
            return Accounts.renew(nobody, localpart, password);
        } catch (final Failure failure) {
            if (failure.exitCode() == Exit.NOT_PERMITTED) {
                throw new Failure(
                        Exit.CONFIG,
                        "the account @"
                                + localpart
                                + " exists on "
                                + nobody.config().homeserver()
                                + " with another password: "
                                + failure.getMessage(),
                        failure);
            }
            throw failure;
        }
    }

    /**
     * The session of {@code keptToken} while it is {@code localpart}'s; null where there is no
     * token, or the homeserver knows it no more or as another account's. Any other refusal is a
     * failure, since only a token said to be unknown is lost.
     */
    static Accounts.@Nullable Session kept(
            final MatrixClient nobody, final String localpart, final @Nullable String keptToken)
            throws Failure {
        if (keptToken == null || keptToken.isBlank()) {
            return null;
        }
        final MatrixClient.Answer whoami =
                nobody.as(keptToken).exchange(Ask.of(MatrixRoutes.WHOAMI), null);
        final String userId = whoami.body().path("user_id").asText("");
        if (whoami.status() == 200 && userId.startsWith("@" + localpart + ":")) {
            return new Accounts.Session(userId, keptToken);
        }
        if (whoami.status() != 200 && !unknownToken(whoami)) {
            throw Accounts.refused("asking whose token is kept for " + localpart, whoami);
        }
        return null;
    }

    static boolean unknownToken(final MatrixClient.Answer whoami) {
        return whoami.status() == 401 && "M_UNKNOWN_TOKEN".equals(whoami.errcode());
    }

    /** A conversation account's poll takes only a login's own account for a person. */
    static SequencedMap<String, String> withLogin(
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
}
