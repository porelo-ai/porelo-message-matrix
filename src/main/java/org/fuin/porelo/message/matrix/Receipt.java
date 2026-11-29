package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * {@code receipt <event id> --by <account>}: what became of a message this account sent, as seen by
 * the account it was for. Porelo names that account, because the transport does not read the
 * message to find out.
 */
final class Receipt {

    private Receipt() {}

    static void run(
            final List<String> args,
            final Config config,
            final Map<String, String> env,
            final PrintStream out,
            final PrintStream err)
            throws Failure {
        if (args.size() != 3 || !"--by".equals(args.get(1))) {
            throw new Failure(Exit.USAGE, "usage: receipt <event id> --by <account>");
        }
        final String eventId = Reference.eventId(args.get(0), env);
        final String by = args.get(2);
        if (!by.startsWith("@") || !by.contains(":")) {
            throw new Failure(
                    Exit.USAGE, "--by must be an account like @name:server, not '" + by + "'");
        }
        final ReceiptService.Answer answer =
                new ReceiptService(new MatrixClient(config))
                        .state(new ReceiptService.Request(eventId, by));
        if (answer.why() != null) {
            err.println("receipt: cannot say: " + answer.why());
        }
        print(out, answer);
    }

    private static void print(final PrintStream out, final ReceiptService.Answer answer) {
        final ObjectNode json = MatrixClient.JSON.createObjectNode().put("state", answer.state());
        final Long at = answer.at();
        if (at != null) {
            json.put("at", Instant.ofEpochMilli(at).toString());
        }
        try {
            out.println(MatrixClient.JSON.writeValueAsString(json));
        } catch (final JacksonException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
    }
}
