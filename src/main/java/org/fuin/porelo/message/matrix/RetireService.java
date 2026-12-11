package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralLogin;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralTask;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.refuseAnotherProjectsCentral;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.resolveCentralRoom;
import static org.fuin.porelo.message.matrix.Provisioning.client;
import static org.fuin.porelo.message.matrix.Provisioning.loginId;
import static org.fuin.porelo.message.matrix.Provisioning.place;
import static org.fuin.porelo.message.matrix.Provisioning.refuseAnotherProjects;

import java.net.URI;
import java.util.Objects;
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
        if (settings.homeserver() != null) {
            return retireCentral(options, settings, held, home);
        }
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
        final Place place = place(settings, held, home);
        refuseAnotherProjects(place, options.project(), task);
        // Asked twice, the homeserver answers the same: retiring again after a failure is harmless.
        AdminRoom.of(place.admin(), place.adminId())
                .deactivate("@" + task + ":" + AdminRoom.server(place.adminId()));
        return new Answer();
    }

    /**
     * Central {@code retire}: checks that {@code @<task>.<login>} is in no other room this login's
     * account is in, then logs in as it with its derived password, leaves the project's room, and
     * logs out every session.
     */
    private static Answer retireCentral(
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
        final URI url = Objects.requireNonNull(settings.homeserver());
        final String configuredRoom = Objects.requireNonNull(settings.room());
        final MatrixClient nobody = client(url, "", settings);
        final MatrixClient asLogin = nobody.as(adminToken);
        final String loginId = loginId(nobody, asLogin, login);
        final String server = AdminRoom.server(loginId);

        final String room = resolveCentralRoom(asLogin, configuredRoom);
        final String localpart = task + "." + login;
        refuseAnotherProjectsCentral(asLogin, server, room, options.project(), localpart);
        try {
            Accounts.retire(nobody, localpart, Accounts.password(secret, localpart), room);
        } catch (final Failure failure) {
            if (failure.exitCode() == Exit.NOT_PERMITTED) {
                throw new Failure(
                        Exit.CONFIG,
                        "the account @"
                                + localpart
                                + " on "
                                + nobody.config().homeserver()
                                + " is not this login's: "
                                + failure.getMessage(),
                        failure);
            }
            throw failure;
        }
        return new Answer();
    }
}
