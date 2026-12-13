package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * {@code settings}: a project's settings for this transport, checked as a draft before anybody
 * commits them - what {@code setup} would refuse anywhere, and what only this machine lacks. It
 * asks nothing of the network, so an editor can call it on every change.
 */
final class SettingsService {

    /**
     * The draft as it came, or why it could not be read, and whether the project may reach only
     * this machine's loopback.
     */
    record Request(byte[] draft, @Nullable String unreadable, boolean loopbackOnly) {

        Request {
            draft = draft.clone();
        }

        Request(final byte[] draft, final boolean loopbackOnly) {
            this(draft, null, loopbackOnly);
        }

        @Override
        public byte[] draft() {
            return draft.clone();
        }
    }

    /**
     * What setup would refuse, and what it would only warn of, each in the order of the keys; and,
     * for a draft with nothing refused, the credential instance the registration token is lent from
     * and the one a person's own credential is held at, each {@code null} where none applies, and
     * the server the draft points at, {@code null} only while anything is refused.
     */
    record Answer(
            List<String> refused,
            List<String> warnings,
            @Nullable String lent,
            @Nullable String person,
            @Nullable String instance) {

        Answer {
            refused = List.copyOf(refused);
            warnings = List.copyOf(warnings);
        }

        /**
         * The installation feature a conversation on this server needs: {@code matrix} for the
         * installation's homeserver behind its gate, else null.
         */
        @Nullable String feature() {
            return ("unix:" + Describe.CLIENT_SOCKET).equals(instance) ? "matrix" : null;
        }

        Answer(final List<String> refused, final List<String> warnings) {
            this(refused, warnings, null, null, null);
        }
    }

    Answer check(final Request request) {
        final List<String> refused = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final JsonNode node;
        if (request.unreadable() != null) {
            refused.add("the settings are not JSON: " + request.unreadable());
            node = MatrixClient.JSON.createObjectNode();
        } else {
            node = read(request.draft(), refused);
        }
        check(node, refused, warnings);
        if (request.loopbackOnly()) {
            offline(node, refused);
        }
        if (!refused.isEmpty()) {
            return new Answer(refused, warnings);
        }
        final @Nullable URI homeserver = homeserver(node);
        return homeserver == null
                ? new Answer(refused, warnings, null, null, ServerInstance.of(null))
                : new Answer(
                        refused,
                        warnings,
                        LentInstances.lent(homeserver),
                        LentInstances.person(homeserver),
                        ServerInstance.of(homeserver));
    }

    /** The homeserver of a draft the general check has passed: refused there, never here. */
    private static @Nullable URI homeserver(final JsonNode node) {
        try {
            return Settings.homeserver(node.path("homeserver"));
        } catch (final Failure failure) {
            return null;
        }
    }

    private static JsonNode read(final byte[] bytes, final List<String> refused) {
        try {
            final JsonNode node = bytes.length == 0 ? null : MatrixClient.JSON.readTree(bytes);
            if (node == null || node.isNull()) {
                return MatrixClient.JSON.createObjectNode();
            }
            if (!node.isObject()) {
                refused.add("the settings are not a JSON object");
                return MatrixClient.JSON.createObjectNode();
            }
            return node;
        } catch (final IOException ex) {
            refused.add("the settings are not JSON: " + ex.getMessage());
            return MatrixClient.JSON.createObjectNode();
        }
    }

    /** An offline project reaches this machine's loopback alone, as setup holds it to. */
    private static void offline(final JsonNode node, final List<String> refused) {
        try {
            final @Nullable URI homeserver = Settings.homeserver(node.path("homeserver"));
            if (homeserver != null && !Lifecycle.loopback(homeserver)) {
                refused.add(
                        "the project may reach only this machine's loopback, and its homeserver is "
                                + Config.shown(homeserver));
            }
        } catch (final Failure failure) {
            // Said already by the general check.
        }
    }

    /**
     * Every finding at once, in the order of the keys - an editor shows them all, not the first.
     */
    private static void check(
            final JsonNode node, final List<String> refused, final List<String> warnings) {
        final Map<String, JsonNode> keys = new TreeMap<>();
        node.properties().forEach(entry -> keys.put(entry.getKey(), entry.getValue()));
        for (final String key : keys.keySet()) {
            if ("ca_certificate".equals(key)) {
                refused.add(Settings.CA_CERTIFICATE_WENT);
            } else if (!Settings.KEYS.contains(key)) {
                refused.add("'" + key + "' is not a setting this transport knows");
            }
        }
        try {
            if (Settings.homeserver(node.path("homeserver")) != null
                    && (node.path("room").isMissingNode() || node.path("room").isNull())) {
                refused.add(Settings.HOMESERVER_WITHOUT_ROOM);
            }
        } catch (final Failure failure) {
            refused.add(failure.getMessage());
        }
        try {
            if (Settings.room(node.path("room")) != null
                    && (node.path("homeserver").isMissingNode()
                            || node.path("homeserver").isNull())) {
                refused.add(Settings.ROOM_WITHOUT_HOMESERVER);
            }
        } catch (final Failure failure) {
            refused.add(failure.getMessage());
        }
        try {
            final Path caFile = Settings.caFile(node.path("ca_file"));
            if (caFile != null && caFile.isAbsolute() && !Files.isReadable(caFile)) {
                warnings.add(
                        "the ca_file "
                                + caFile
                                + " is not there, or not readable, on this machine");
            }
        } catch (final Failure failure) {
            refused.add(failure.getMessage());
        }
        try {
            if (!Settings.verify(node.path("tls_verify"))) {
                warnings.add(
                        "tls_verify off checks no certificate: for development only, not recommended");
                if (!node.path("ca_file").isMissingNode() && !node.path("ca_file").isNull()) {
                    refused.add(Settings.CONTRADICTION);
                }
            }
        } catch (final Failure failure) {
            refused.add(failure.getMessage());
        }
    }
}
