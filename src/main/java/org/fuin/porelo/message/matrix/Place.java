package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;

/**
 * Where the verbs after {@code setup} act: the homeserver and the provisioning account Porelo
 * holds.
 */
record Place(URI url, MatrixClient nobody, MatrixClient admin, String adminId) {

    /** Where the verbs after {@code setup} act, from the secrets Porelo kept from it. */
    static Place place(final Held held) throws Failure {
        final String homeserver =
                held.required(Config.HOMESERVER, "the project's secrets from setup are missing");
        final URI url = Config.homeserver(homeserver);
        notTheGate(url);
        final MatrixClient nobody = client(url, "");
        final MatrixClient admin =
                nobody.as(
                        held.required(
                                Config.ADMIN_TOKEN,
                                "the account's secrets from setup are missing"));
        return new Place(url, nobody, admin, Administrator.id(nobody, admin));
    }

    /**
     * Refuses the homeserver Porelo kept from {@code setup} where it is this machine's gate, which
     * has rooms only for conversations, so no verb without one sends a token there.
     */
    static void notTheGate(final URI kept) throws Failure {
        if (Settings.hosted(kept)) {
            throw new Failure(
                    Exit.CONFIG,
                    "the homeserver Porelo kept from setup is this machine's, behind its gate, and"
                            + " serves only a conversation (--conversation)");
        }
    }

    /** A client of the homeserver at {@code url}, acting as {@code token}. */
    static MatrixClient client(final URI url, final String token) throws Failure {
        return new MatrixClient(new Config(url, token));
    }

    /** The room an alias names, as the homeserver answered it; nothing else is taken for one. */
    static String roomId(final JsonNode found, final String alias) throws Failure {
        final JsonNode id = found.path("room_id");
        if (!id.isTextual() || !id.asText().startsWith("!")) {
            throw new Failure(Exit.PROTOCOL, "the homeserver named no room for " + alias);
        }
        return id.asText();
    }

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
}
