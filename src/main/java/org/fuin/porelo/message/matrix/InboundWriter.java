package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.AtomicFiles.writeAtomically;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;

/** Writes inbound messages with their signatures, senders, and references. */
final class InboundWriter {

    private InboundWriter() {}

    /**
     * Writes one room message if it is a Porelo message, and answers whether it was one. What makes
     * it one is the signature field this transport puts beside every message it sends - never the
     * message's own content, which the transport does not read. A person's chat in the room has no
     * such field; whether and how it reaches a task is Porelo's to decide, not the transport's. The
     * message is its own field, never the body, which is the line for a person; an event of the
     * earlier form, the message in the body, is skipped too.
     */
    static boolean deliver(final JsonNode event, final Path inbound, final Path stateDir)
            throws Failure {
        final JsonNode content = event.path("content");
        // A redacted message keeps its event and loses its content, so it is no Porelo message
        // either.
        if (!content.has(SendService.SIGNATURE_FIELD)
                || !content.path(SendService.MESSAGE_FIELD).isTextual()) {
            return false;
        }
        final String eventId = event.path("event_id").asText("");
        if (eventId.isEmpty()) {
            throw new Failure(Exit.PROTOCOL, "the sync returned a message without an event id");
        }
        final String reference = Reference.of(eventId, event.path("origin_server_ts").asLong(0));
        final String name = reference + ".json";
        // What the name stands for, before the message appears: read is handed the name back.
        Reference.remember(stateDir, reference, eventId);
        final byte[] signature = signature(content);
        // The signature first, so the message never appears without the one it came with. A message
        // that
        // came with none gets no .sig at all, and Porelo holds it as having arrived without a
        // signature.
        if (signature.length > 0) {
            writeAtomically(inbound.resolve(name + ".sig"), signature, inbound);
        }
        // Whose account sent it, as the homeserver says: every task reads the room, and Porelo
        // leaves the sender
        // out. Written before the message too, so the message never appears without it.
        writeAtomically(
                inbound.resolve(name + ".sender"),
                event.path("sender").asText("").getBytes(StandardCharsets.UTF_8),
                inbound);
        writeAtomically(
                inbound.resolve(name),
                content.path(SendService.MESSAGE_FIELD).asText().getBytes(StandardCharsets.UTF_8),
                inbound);
        return true;
    }

    /**
     * What travelled beside the body, byte for byte - or nothing, when it is empty or not base64.
     */
    private static byte[] signature(final JsonNode content) {
        final JsonNode field = content.path(SendService.SIGNATURE_FIELD);
        if (!field.isTextual()) {
            return new byte[0];
        }
        try {
            return Base64.getDecoder().decode(field.asText());
        } catch (final IllegalArgumentException ex) {
            return new byte[0];
        }
    }
}
