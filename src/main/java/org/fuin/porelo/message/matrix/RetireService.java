package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralLogin;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.centralTask;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.refuseAnotherProjectsCentral;
import static org.fuin.porelo.message.matrix.CentralRoomPolicy.resolveCentralRoom;
import static org.fuin.porelo.message.matrix.Provisioning.client;
import static org.fuin.porelo.message.matrix.Provisioning.loginId;
import static org.fuin.porelo.message.matrix.Provisioning.place;
import static org.fuin.porelo.message.matrix.Provisioning.refuseAnotherProjects;
import static org.fuin.porelo.message.matrix.Provisioning.required;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.Objects;
import org.fuin.porelo.message.matrix.Provisioning.Place;

/** {@code retire}: a task's account taken out of the project's room and deactivated. */
final class RetireService {

    private final Held held;

    private final OwnHomeserver home;

    RetireService(final Held held, final OwnHomeserver home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the project and the settings handed on stdin. */
    ObjectNode answer(final LifecycleRequest options, final Settings settings) throws Failure {
        return retire(options, settings, held, home);
    }

    private static ObjectNode retire(
            final LifecycleRequest options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        if (settings.homeserver() != null) {
            return retireCentral(options, settings, held, home);
        }
        final String task = required(options.task(), "--task");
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
        return MatrixClient.JSON.createObjectNode();
    }

    /**
     * Central {@code retire}: checks that {@code @<task>.<login>} is in no other room this login's
     * account is in, then logs in as it with its derived password, leaves the project's room, and
     * logs out every session.
     */
    private static ObjectNode retireCentral(
            final LifecycleRequest options,
            final Settings settings,
            final Held held,
            final OwnHomeserver home)
            throws Failure {
        final String task = centralTask(options);
        final String login = centralLogin(options, held, home);
        final String secret =
                required(
                        held,
                        Config.MACHINE_SECRET,
                        "the account's secrets from setup are missing");
        final String adminToken =
                required(held, Config.ADMIN_TOKEN, "the account's secrets from setup are missing");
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
        return MatrixClient.JSON.createObjectNode();
    }
}
