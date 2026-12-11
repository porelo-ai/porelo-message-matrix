package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralLogin;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralTask;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.checkCentralRoom;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.refuseAnotherProjectsCentral;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.resolveCentralRoom;
import static org.fuin.porelo.message.matrix.Place.client;
import static org.fuin.porelo.message.matrix.Place.elsewhereToken;
import static org.fuin.porelo.message.matrix.Place.place;
import static org.fuin.porelo.message.matrix.ProjectAccounts.account;
import static org.fuin.porelo.message.matrix.ProjectAccounts.central;
import static org.fuin.porelo.message.matrix.ProjectAccounts.derivedAccount;
import static org.fuin.porelo.message.matrix.ProjectAccounts.loginId;
import static org.fuin.porelo.message.matrix.ProjectAccounts.refuseAnotherProjects;
import static org.fuin.porelo.message.matrix.RoomMembership.joinRoom;

import java.net.URI;
import java.util.Objects;
import java.util.SequencedMap;
import org.jspecify.annotations.Nullable;

/**
 * {@code enroll}: a task's account in the project's room, made or taken back with a fresh token.
 */
final class EnrollService {

    /** What {@code enroll} is asked: which task of which project, and the nickname it shows. */
    record Request(
            String project,
            String task,
            @Nullable String display,
            @Nullable String login,
            boolean loopbackOnly)
            implements Lifecycle.Request {}

    /**
     * What Porelo keeps of a task's account: its secrets, its address, and whether {@code retire}
     * must take it back when the task stops. The secrets hold its token, so they are never shown.
     */
    record Answer(SequencedMap<String, String> secrets, String address, boolean leaves)
            implements Lifecycle.Answer {
        @Override
        public String toString() {
            return "Answer[address=" + address + ", leaves=" + leaves + "]";
        }
    }

    private final Held held;

    private final OwnHomeserver home;

    EnrollService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    Answer answer(final Request request, final Settings settings) throws Failure {
        return enroll(request, settings, held, home);
    }

    private static Answer enroll(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        refuseANameNoTask(options);
        if (settings.homeserver() != null) {
            return enrollCentral(options, settings, held, home);
        }
        final String task = options.task();
        final Place place = place(settings, held, home);
        refuseAnotherProjects(place, options.project(), task);
        final Accounts.Session account =
                account(
                        place.nobody(),
                        place.admin(),
                        place.adminId(),
                        options.project(),
                        task,
                        null,
                        place.registrationToken(settings, held, home));
        // A person reading the room sees the task's nickname, or its name - not an id. Enrolled
        // again with
        // another, the account is renamed: its id, and so every address Porelo keeps, stays.
        place.nobody()
                .as(account.accessToken())
                .put(
                        "/_matrix/client/v3/profile/"
                                + MatrixClient.segment(account.userId())
                                + "/displayname",
                        MatrixClient.JSON
                                .createObjectNode()
                                .put(
                                        "displayname",
                                        options.display() == null ? task : options.display()));
        joinRoom(place.admin(), place.room(options.project()), account, place.nobody());
        // The address is no secret: whom Porelo names with receipt --by, for what another task sent
        // this one.
        return new Answer(
                settings.environment(place.url(), account.accessToken()), account.userId(), false);
    }

    /**
     * Central {@code enroll}: registers (or logs in alone as) {@code @<task>.<login>} with its
     * derived password, sets its display name, and invites and joins it into the project's room
     * after checking that no other room this login's account is in holds it.
     */
    private static Answer enrollCentral(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String task = centralTask(options.task());
        final String login = centralLogin(options.login(), held, home);
        final String secret =
                held.required(
                        Config.MACHINE_SECRET, "the account's secrets from setup are missing");
        final String adminToken =
                held.required(Config.ADMIN_TOKEN, "the account's secrets from setup are missing");
        final String registrationToken = elsewhereToken(settings, held);
        final URI url = Objects.requireNonNull(settings.homeserver());
        final String configuredRoom = Objects.requireNonNull(settings.room());
        final MatrixClient nobody = client(url, "", settings);
        final MatrixClient asLogin = nobody.as(adminToken);
        final String loginId = loginId(nobody, asLogin, login);
        final String server = AdminRoom.server(loginId);

        final String room = resolveCentralRoom(asLogin, configuredRoom);
        final String localpart = task + "." + login;
        refuseAnotherProjectsCentral(asLogin, server, room, options.project(), localpart);
        checkCentralRoom(asLogin, configuredRoom, room, false);

        final Accounts.Session account =
                derivedAccount(nobody, localpart, secret, null, registrationToken);
        nobody.as(account.accessToken())
                .put(
                        "/_matrix/client/v3/profile/"
                                + MatrixClient.segment(account.userId())
                                + "/displayname",
                        MatrixClient.JSON
                                .createObjectNode()
                                .put(
                                        "displayname",
                                        options.display() == null ? task : options.display()));
        joinRoom(asLogin, room, account, nobody);
        // retire takes it out of the room and frees its name, so Porelo retires it when it stops.
        return new Answer(
                central(settings.environment(url, account.accessToken()), login),
                account.userId(),
                true);
    }

    /**
     * Refuses a task name {@code members} would not read back as a task of the project, before
     * anything is made: such a task would get no line meant for it.
     */
    private static void refuseANameNoTask(final Request options) throws Failure {
        final String task = options.task();
        if (!Members.task(task, options.project())) {
            if (("porelo-" + options.project() + "-").startsWith("porelo-relay-")) {
                throw new Failure(
                        Exit.CONFIG,
                        "project "
                                + options.project()
                                + " can enroll no task: porelo-relay-… names only a project's relay");
            }
            throw new Failure(
                    Exit.CONFIG,
                    "'"
                            + task
                            + "' is not a task name of project "
                            + options.project()
                            + ": a task is enrolled as porelo-"
                            + options.project()
                            + "-<task>, not ending in a dot");
        }
    }
}
