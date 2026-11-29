package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Lifecycle.loopback;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * What several lifecycle verbs share: finding where they act, an account made or taken back, a room
 * joined, who is in other rooms, and the poll position a verb forgets. Each takes what it needs,
 * and none reads the environment.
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

    /** Whether the login's account holds an invitation into the configured room. */
    static boolean invited(final MatrixClient asLogin, final String configuredRoom) throws Failure {
        final String roomId;
        if (configuredRoom.startsWith("#")) {
            final JsonNode found =
                    asLogin.find(
                            "/_matrix/client/v3/directory/room/"
                                    + MatrixClient.segment(configuredRoom));
            if (found == null) {
                return false;
            }
            roomId = found.path("room_id").asText("");
        } else {
            roomId = configuredRoom;
        }
        final String filter =
                "{\"room\":{\"timeline\":{\"limit\":0},\"state\":{\"types\":[]},"
                        + "\"ephemeral\":{\"types\":[]},\"account_data\":{\"types\":[]}},"
                        + "\"presence\":{\"types\":[]},\"account_data\":{\"types\":[]}}";
        final JsonNode sync =
                asLogin.get(
                        "/_matrix/client/v3/sync?timeout=0&filter=" + MatrixClient.segment(filter));
        return sync.path("rooms").path("invite").has(roomId);
    }

    /**
     * Checks that {@code roomId} is invite-only and forbids guests; when {@code leaveWhenWrong} is
     * true, leaves the room before refusing with 78.
     */
    static void checkCentralRoom(
            final MatrixClient asLogin,
            final String configuredRoom,
            final String roomId,
            final boolean leaveWhenWrong)
            throws Failure {
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(roomId);
        final @Nullable JsonNode joinRules;
        final @Nullable JsonNode guestAccess;
        try {
            joinRules = asLogin.find(path + "/state/m.room.join_rules");
            guestAccess = asLogin.find(path + "/state/m.room.guest_access");
        } catch (final Failure failure) {
            if (failure.exitCode() != Exit.NOT_PERMITTED) {
                throw failure;
            }
            throw new Failure(
                    Exit.CONFIG,
                    "the login's account is not in the project's room "
                            + configuredRoom
                            + ": invite it and run setup again",
                    failure);
        }
        final String joinRule = joinRules == null ? "" : joinRules.path("join_rule").asText("");
        final List<String> wrong = new ArrayList<>();
        if (!"invite".equals(joinRule)) {
            wrong.add("its join rule is " + joinRule + ", not invite");
        }
        if (guestAccess == null
                || !"forbidden".equals(guestAccess.path("guest_access").asText(""))) {
            wrong.add("guests are not forbidden");
        }
        if (!wrong.isEmpty()) {
            if (leaveWhenWrong) {
                asLogin.post(path + "/leave", MatrixClient.JSON.createObjectNode());
            }
            throw new Failure(
                    Exit.CONFIG,
                    configuredRoom
                            + " cannot be used as the project's room: "
                            + String.join("; ", wrong));
        }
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

    // --- enroll, retire, join, part
    // ----------------------------------------------------------------------------

    static String centralTask(final LifecycleRequest options) throws Failure {
        final String task = required(options.task(), "--task");
        // Provisioning and relay names are reserved for the transport.
        if (Administrator.ADMIN.equals(task)
                || task.startsWith("porelo-relay-")
                || task.startsWith(Administrator.ADMIN + ".")) {
            throw new Failure(
                    Exit.CONFIG, "'" + task + "' is a transport account name, not a task's");
        }
        return task;
    }

    /** A central account's poll and send take only a login's own account for a person. */
    static Map<String, String> central(final Map<String, String> environment, final String login) {
        environment.put(Config.LOGIN, login);
        return environment;
    }

    static String centralLogin(
            final LifecycleRequest options, final Held held, final OwnHomeserver home)
            throws Failure {
        final String keptLogin = held.login();
        if (keptLogin != null && !keptLogin.isBlank()) {
            Login.name(keptLogin);
        }
        if (options.login() != null
                && keptLogin != null
                && !keptLogin.isBlank()
                && !options.login().equals(keptLogin)) {
            throw new Failure(
                    Exit.CONFIG,
                    "--login "
                            + options.login()
                            + " does not match "
                            + Config.LOGIN
                            + " ("
                            + keptLogin
                            + ") in the environment");
        }
        return Login.name(
                options.login() != null
                        ? options.login()
                        : required(
                                held,
                                Config.LOGIN,
                                "a central homeserver needs --login to name this person"));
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

    static String resolveCentralRoom(final MatrixClient asMachine, final String configuredRoom)
            throws Failure {
        if (!configuredRoom.startsWith("#")) {
            return configuredRoom;
        }
        final JsonNode found =
                asMachine.find(
                        "/_matrix/client/v3/directory/room/"
                                + MatrixClient.segment(configuredRoom));
        if (found == null) {
            throw new Failure(
                    Exit.CONFIG,
                    "the project's room " + configuredRoom + " does not exist on the homeserver");
        }
        return found.path("room_id").asText("");
    }

    static void refuseAnotherProjectsCentral(
            final MatrixClient asMachine,
            final String server,
            final String room,
            final String project,
            final String localpart)
            throws Failure {
        final String userId = "@" + localpart + ":" + server;
        final String other = membersElsewhereCentral(asMachine, room).get(userId);
        if (other != null) {
            throw new Failure(
                    Exit.CONFIG,
                    userId
                            + " is in another room ("
                            + other
                            + "), not only project "
                            + project
                            + "'s: two projects give one task name, and it is left as it is");
        }
    }

    /**
     * Who is joined or invited in another room {@code asMachine} is in than {@code room}, each with
     * that room's id.
     */
    static Map<String, String> membersElsewhereCentral(
            final MatrixClient asMachine, final String room) throws Failure {
        final Map<String, String> members = new HashMap<>();
        for (final JsonNode joined :
                asMachine.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            final String id = joined.asText("");
            if (id.isEmpty() || id.equals(room)) {
                continue;
            }
            final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(id);
            for (final JsonNode member : asMachine.get(path + "/members").path("chunk")) {
                final String membership = member.path("content").path("membership").asText("");
                if ("join".equals(membership) || "invite".equals(membership)) {
                    members.putIfAbsent(member.path("state_key").asText(""), id);
                }
            }
        }
        return members;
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
     * A person another project's room already has keeps their account as it is: the administrator
     * invites it into this room, once, and the person accepts in their own client. No password is
     * set, no session ended, and the nickname is the person's own.
     */
    static ObjectNode invited(
            final LifecycleRequest options,
            final Place place,
            final String person,
            final String id,
            final String room)
            throws Failure {
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(room);
        final JsonNode member =
                place.admin().find(path + "/state/m.room.member/" + MatrixClient.segment(id));
        final String membership = member == null ? "" : member.path("membership").asText("");
        if (!"join".equals(membership) && !"invite".equals(membership)) {
            place.admin()
                    .post(
                            path + "/invite",
                            MatrixClient.JSON.createObjectNode().put("user_id", id));
        }
        final boolean loopback = loopback(place.url());
        final String alias =
                ProjectRoom.alias(options.project(), AdminRoom.server(place.adminId()));
        final ObjectNode answer = MatrixClient.JSON.createObjectNode();
        final ObjectNode login = answer.putObject("login");
        login.put("homeserver", place.url().toString())
                .put("user", id)
                .put("room", alias)
                .put("loopback", Boolean.toString(loopback));
        if (loopback) {
            login.put("port", Integer.toString(place.url().getPort()));
        }
        answer.put("invited", true);
        answer.put(
                "shown",
                person
                        + " has a Matrix account here already, "
                        + id
                        + ", and is invited into "
                        + alias
                        + ": accept the invitation in the client signed in as "
                        + id
                        + "; the password stays as it is.");
        return answer;
    }

    /** The room an alias names, as the homeserver answered it; nothing else is taken for one. */
    static String roomId(final JsonNode found, final String alias) throws Failure {
        final JsonNode id = found.path("room_id");
        if (!id.isTextual() || !id.asText().startsWith("!")) {
            throw new Failure(Exit.PROTOCOL, "the homeserver named no room for " + alias);
        }
        return id.asText();
    }

    static boolean joined(final MatrixClient client, final String room) throws Failure {
        for (final JsonNode id :
                client.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            if (room.equals(id.asText(""))) {
                return true;
            }
        }
        return false;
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

    // --- clear
    // ------------------------------------------------------------------------------------------

    /**
     * Who is joined or invited in another project's room than {@code room}, each with that room's
     * alias: the rooms the administrator is in whose alias is a project's. A null {@code room}
     * includes every project.
     */
    static Map<String, String> membersElsewhere(
            final MatrixClient admin, final String server, @Nullable final String room)
            throws Failure {
        final Map<String, String> members = new HashMap<>();
        for (final JsonNode joined :
                admin.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            final String id = joined.asText("");
            if (id.isEmpty() || id.equals(room)) {
                continue;
            }
            final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(id);
            final JsonNode canonical = admin.find(path + "/state/m.room.canonical_alias");
            final String alias = canonical == null ? "" : canonical.path("alias").asText("");
            if (!alias.startsWith("#porelo-") || !alias.endsWith(":" + server)) {
                continue;
            }
            for (final JsonNode member : admin.get(path + "/members").path("chunk")) {
                final String membership = member.path("content").path("membership").asText("");
                if ("join".equals(membership) || "invite".equals(membership)) {
                    members.putIfAbsent(member.path("state_key").asText(""), alias);
                }
            }
        }
        return members;
    }

    /** How long {@code clear} waits for the relay's poll to end: its long sync and a margin. */
    static final Duration POLL_WAIT = Duration.ofSeconds(45);

    static final Duration LOCK_CHECK = Duration.ofMillis(250);

    /** How long {@code clear} waits for the relay's poll to end. */
    static Duration pollWait() {
        return PollService.outlastingASync(Limits.services(POLL_WAIT));
    }

    /**
     * Forgets the relay's poll position and its lock, holding the lock the poll takes: a poll still
     * in its long sync would otherwise write the position back once it answers. It waits for such a
     * poll to end, and past the wait keeps the position and says why.
     */
    static void forgetPosition(
            final Path stateDir,
            final String key,
            final String relay,
            final ClearReport report,
            final Duration wait) {
        forgetPosition(stateDir, key, relay, report, wait, position -> true);
    }

    /**
     * As {@link #forgetPosition(Path, String, String, ClearReport, Duration)}, for a position
     * {@code forgettable} says goes, asked of it under the lock: a poll that ended during the wait
     * may have saved another. A position it keeps as read without the lock does not wait for a
     * poll.
     */
    static void forgetPosition(
            final Path stateDir,
            final String key,
            final String relay,
            final ClearReport report,
            final Duration wait,
            final Predicate<PollService.Position> forgettable) {
        final Path lockFile = stateDir.resolve(key + ".lock");
        if (!Files.exists(lockFile) && !Files.exists(stateDir.resolve(key + ".since"))) {
            return;
        }
        if (!mayForget(stateDir.resolve(key + ".since"), forgettable)) {
            return;
        }
        try (FileChannel channel =
                FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            final FileLock held = awaitLock(channel, wait);
            if (held == null) {
                report.kept(
                        "the poll position of " + relay,
                        "a poll of it was still running after "
                                + wait.toSeconds()
                                + " s; clear again once it has ended");
                return;
            }
            try (held) {
                if (!forgettable.test(PollService.readPosition(stateDir.resolve(key + ".since")))) {
                    return;
                }
                if (Files.deleteIfExists(stateDir.resolve(key + ".since"))) {
                    report.removed("the poll position of " + relay);
                }
                Files.deleteIfExists(lockFile);
            }
        } catch (final IOException | Failure ex) {
            report.kept("the poll position of " + relay, ex.getMessage());
        }
    }

    /**
     * Whether the position, read without the lock, may go: {@code poll} replaces it in one atomic
     * move, so the read is whole. Only a position naming its rooms says that nothing goes; without
     * them, a poll still running may yet save one from rooms it read before. A read that fails is
     * asked again under the lock, which reports it.
     */
    static boolean mayForget(
            final Path position, final Predicate<PollService.Position> forgettable) {
        try {
            final PollService.Position read = PollService.readPosition(position);
            return read.rooms().isEmpty() || forgettable.test(read);
        } catch (final Failure ex) {
            return true;
        }
    }

    static @Nullable FileLock awaitLock(final FileChannel channel, final Duration wait)
            throws IOException {
        final Instant deadline = Instant.now().plus(wait);
        while (true) {
            try {
                final FileLock lock = channel.tryLock();
                if (lock != null) {
                    return lock;
                }
            } catch (final OverlappingFileLockException ex) {
                // A poll in this process holds it: waited for like any other.
            }
            if (!Instant.now().isBefore(deadline)) {
                return null;
            }
            try {
                Thread.sleep(Limits.polling(LOCK_CHECK));
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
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

    /** Into the room: invited by the administrator and joined, unless it is in already. */
    static void joinRoom(
            final MatrixClient admin,
            final String room,
            final Accounts.Session account,
            final MatrixClient nobody)
            throws Failure {
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(room);
        final JsonNode member =
                admin.find(path + "/state/m.room.member/" + MatrixClient.segment(account.userId()));
        final String membership = member == null ? "" : member.path("membership").asText("");
        if ("join".equals(membership)) {
            return;
        }
        if (!"invite".equals(membership)) {
            admin.post(
                    path + "/invite",
                    MatrixClient.JSON.createObjectNode().put("user_id", account.userId()));
        }
        nobody.as(account.accessToken())
                .post(
                        "/_matrix/client/v3/join/" + MatrixClient.segment(room),
                        MatrixClient.JSON.createObjectNode());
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
