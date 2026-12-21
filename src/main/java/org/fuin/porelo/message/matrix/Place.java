package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;

/** How the lifecycle verbs reach the machine's homeserver, and read a room an alias names there. */
final class Place {

    private Place() {}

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
}
