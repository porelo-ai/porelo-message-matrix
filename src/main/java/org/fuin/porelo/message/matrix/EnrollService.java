package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Place.place;
import static org.fuin.porelo.message.matrix.ProjectAccounts.account;
import static org.fuin.porelo.message.matrix.ProjectAccounts.refuseAnotherProjects;
import static org.fuin.porelo.message.matrix.RoomMembership.joinRoom;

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
        refuseANameNoTask(options.project(), options.task());
        final String task = options.task();
        final Place place = place(held);
        refuseAnotherProjects(place, options.project(), task);
        final Accounts.Session account =
                account(
                        place.nobody(),
                        place.admin(),
                        place.adminId(),
                        options.project(),
                        task,
                        null,
                        home.registrationToken());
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
     * Refuses a task name {@code members} would not read back as a task of the project, before
     * anything is made: such a task would get no line meant for it.
     */
    static void refuseANameNoTask(final String project, final String task) throws Failure {
        if (!Members.task(task, project)) {
            if (("porelo-" + project + "-").startsWith("porelo-relay-")) {
                throw new Failure(
                        Exit.CONFIG,
                        "project "
                                + project
                                + " can enroll no task: porelo-relay-… names only a project's relay");
            }
            throw new Failure(
                    Exit.CONFIG,
                    "'"
                            + task
                            + "' is not a task name of project "
                            + project
                            + ": a task is enrolled as porelo-"
                            + project
                            + "-<task>, not ending in a dot");
        }
    }
}
