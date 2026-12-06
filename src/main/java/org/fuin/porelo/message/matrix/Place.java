package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;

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

    /**
     * A homeserver elsewhere's registration token: lent from the person's vault among the secrets
     * on the input, for the verbs {@code describe} names.
     */
    static String elsewhereToken(final Settings settings, final Held held) throws Failure {
        return settings.hosted()
                ? ""
                : held.required(
                        Config.REGISTRATION_TOKEN,
                        "the project's homeserver is not this account's own; put its token in the"
                                + " person's vault, and Porelo lends it");
    }
}
