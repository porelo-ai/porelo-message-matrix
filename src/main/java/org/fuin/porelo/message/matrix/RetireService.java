package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Place.place;
import static org.fuin.porelo.message.matrix.ProjectAccounts.refuseAnotherProjects;

import org.jspecify.annotations.Nullable;

/** {@code retire}: a task's account taken out of the project's room and deactivated. */
final class RetireService {

    /** What {@code retire} is asked: which task of which project. */
    record Request(String project, String task, @Nullable String login)
            implements Lifecycle.Request {}

    /** Nothing to keep: the account is gone. */
    record Answer() implements Lifecycle.Answer {}

    private final Held held;

    private final OwnHomeserver home;

    RetireService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    Answer answer(final Request request, final Settings settings) throws Failure {
        return retire(request, settings, held, home);
    }

    private static Answer retire(
            final Request options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String task = options.task();
        // Only a task's account is retired: a person's, the relay's or the administrator's never.
        if (!Members.task(task, options.project())) {
            throw new Failure(
                    Exit.CONFIG,
                    "'"
                            + task
                            + "' is not a task name of project "
                            + options.project()
                            + ": only a task's account porelo-"
                            + options.project()
                            + "-<task> is retired");
        }
        final Place place = place(held);
        refuseAnotherProjects(place, options.project(), task);
        // Asked twice, the homeserver answers the same: retiring again after a failure is harmless.
        AdminRoom.of(place.admin(), place.adminId())
                .deactivate("@" + task + ":" + AdminRoom.server(place.adminId()));
        return new Answer();
    }
}
