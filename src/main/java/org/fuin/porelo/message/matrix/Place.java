package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;

/**
 * Where the verbs after {@code setup} act: the homeserver and the provisioning account Porelo
 * holds.
 */
record Place(URI url, MatrixClient nobody, MatrixClient admin, String adminId) {

    /** Where the verbs after {@code setup} act, from the secrets Porelo kept from it. */
    static Place place(final Settings settings, final Held held, final OwnHomeserver home)
            throws Failure {
        final String homeserver =
                held.required(Config.HOMESERVER, "the project's secrets from setup are missing");
        final URI url = Config.homeserver(homeserver);
        final MatrixClient nobody = client(url, "", settings);
        final MatrixClient admin =
                nobody.as(
                        held.required(
                                Config.ADMIN_TOKEN,
                                "the account's secrets from setup are missing"));
        return new Place(url, nobody, admin, Administrator.id(nobody, admin));
    }

    /** A client of the homeserver at {@code url}, trusting it as the settings say. */
    static MatrixClient client(final URI url, final String token, final Settings settings)
            throws Failure {
        return new MatrixClient(new Config(url, token, settings.caFile(), settings.verifyTls()));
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
