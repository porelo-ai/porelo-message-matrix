package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.RoomMembership.membersElsewhere;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What several lifecycle verbs share: finding where they act and an account made or taken back.
 * Each takes what it needs, and none reads the environment.
 */
final class Provisioning {

    private Provisioning() {}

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
    static Map<String, String> central(final Map<String, String> environment, final String login) {
        environment.put(Config.LOGIN, login);
        return environment;
    }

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

    /** The room an alias names, as the homeserver answered it; nothing else is taken for one. */
    static String roomId(final JsonNode found, final String alias) throws Failure {
        final JsonNode id = found.path("room_id");
        if (!id.isTextual() || !id.asText().startsWith("!")) {
            throw new Failure(Exit.PROTOCOL, "the homeserver named no room for " + alias);
        }
        return id.asText();
    }

    static String localPerson(final LifecycleRequest options, final Settings settings)
            throws Failure {
        final String person = required(options.person(), "--person");
        if (person.startsWith(Administrator.ADMIN)) {
            throw new Failure(
                    Exit.USAGE,
                    "a person's name must not begin with '"
                            + Administrator.ADMIN
                            + "', which the machinery's accounts use");
        }
        if (settings.homeserver() != null) {
            throw new Failure(Exit.NOT_PERMITTED, "people are managed at the homeserver itself");
        }
        return person;
    }

    /**
     * Where the verbs after {@code setup} act: the homeserver and the provisioning account Porelo
     * holds.
     */
    record Place(URI url, MatrixClient nobody, MatrixClient admin, String adminId) {

        String room(final String project) throws Failure {
            final JsonNode found =
                    admin.find(
                            "/_matrix/client/v3/directory/room/"
                                    + MatrixClient.segment(
                                            ProjectRoom.alias(project, AdminRoom.server(adminId))));
            if (found == null) {
                throw new Failure(
                        Exit.CONFIG,
                        "the project's room "
                                + ProjectRoom.alias(project, AdminRoom.server(adminId))
                                + " does not exist: setup has not run for it");
            }
            return ProjectRoom.ours(
                    admin,
                    adminId,
                    ProjectRoom.alias(project, AdminRoom.server(adminId)),
                    found.path("room_id").asText());
        }

        String registrationToken(final Settings settings, final Held held, final OwnHomeserver home)
                throws Failure {
            return settings.homeserver() == null
                    ? home.registrationToken()
                    : elsewhereToken(settings, held);
        }
    }

    /**
     * A homeserver elsewhere's registration token: lent from the person's vault among the secrets
     * on the input, for the verbs {@code describe} names.
     */
    static String elsewhereToken(final Settings settings, final Held held) throws Failure {
        return settings.hosted()
                ? ""
                : required(
                        held,
                        Config.REGISTRATION_TOKEN,
                        "the project's homeserver is not this account's own; put its token in the"
                                + " person's vault, and Porelo lends it");
    }

    static Place place(final Settings settings, final Held held, final OwnHomeserver home)
            throws Failure {
        final String homeserver =
                required(held, Config.HOMESERVER, "the project's secrets from setup are missing");
        final URI url = Config.homeserver(homeserver);
        final MatrixClient nobody = client(url, "", settings);
        final MatrixClient admin =
                nobody.as(
                        required(
                                held,
                                Config.ADMIN_TOKEN,
                                "the account's secrets from setup are missing"));
        return new Place(url, nobody, admin, Administrator.id(nobody, admin));
    }

    /**
     * An account for {@code localpart}: the one whose token Porelo holds, a new one, or - when it
     * exists and its token is gone - the same one with a fresh password, used once to log in.
     */
    static Accounts.Session account(
            final MatrixClient nobody,
            final MatrixClient admin,
            final String adminId,
            final String localpart,
            @Nullable final String token,
            final String registrationToken)
            throws Failure {
        final String id = "@" + localpart + ":" + AdminRoom.server(adminId);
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

    static MatrixClient client(final URI url, final String token, final Settings settings)
            throws Failure {
        return new MatrixClient(new Config(url, token, settings.caFile(), settings.verifyTls()));
    }

    static void put(final ObjectNode node, final Map<String, String> values) {
        values.forEach(node::put);
    }

    static String required(@Nullable final String value, final String option) throws Failure {
        if (value == null) {
            throw new Failure(Exit.USAGE, option + " is missing");
        }
        return value;
    }

    static String required(final Held held, final String key, final String why) throws Failure {
        final String value = held.get(key);
        if (value == null || value.isBlank()) {
            throw new Failure(Exit.CONFIG, key + " is not set: " + why);
        }
        return value;
    }
}
