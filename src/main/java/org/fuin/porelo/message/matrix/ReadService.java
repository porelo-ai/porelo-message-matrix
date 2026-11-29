package org.fuin.porelo.message.matrix;

/**
 * This account has read a message, said in the room as its read receipt, so the sender's {@code
 * receipt} answers {@code read}.
 */
final class ReadService {

    private final MatrixClient client;

    ReadService(final MatrixClient client) {
        this.client = client;
    }

    /** Marks {@code eventId} read in the room that holds it. */
    void read(final String eventId) throws Failure {
        final String room = ReceiptService.roomOf(client, eventId);
        if (room == null) {
            throw new Failure(Exit.NOT_PERMITTED, "no room this account is in holds " + eventId);
        }
        // A read receipt marks everything up to the event; posting it again changes nothing.
        client.post(
                "/_matrix/client/v3/rooms/"
                        + MatrixClient.segment(room)
                        + "/receipt/m.read/"
                        + MatrixClient.segment(eventId),
                MatrixClient.JSON.createObjectNode());
    }
}
