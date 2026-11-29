package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * {@code send <file> <sig> --to <room> [--shown <line>] [--mention <user>]...}: one message and its
 * detached signature become one room event, and the event's id is printed as the reference Porelo
 * keeps.
 */
final class Send {

    private Send() {}

    /**
     * With {@code central}, a central homeserver's account, {@code --to} a user reaches only a
     * login's own account: a question is never asked of another person's task or relay.
     */
    static void run(
            final List<String> args,
            final Config config,
            final boolean central,
            final PrintStream out)
            throws Failure {
        final SendService.Request request = request(args, central);
        final String event = new SendService(new MatrixClient(config)).send(request);
        // Porelo keeps this beside the sent message and hands the reference back to receipt,
        // unread.
        try {
            out.println(
                    MatrixClient.JSON.writeValueAsString(
                            MatrixClient.JSON.createObjectNode().put("reference", event)));
        } catch (final JacksonException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
    }

    /** The command line as a request, refused with 64 before any file is read. */
    static SendService.Request request(final List<String> args, final boolean central)
            throws Failure {
        @Nullable String room = null;
        @Nullable Path shown = null;
        final Set<String> mentions = new LinkedHashSet<>();
        boolean wrong = false;
        for (int i = 2; i + 1 < args.size() && args.size() % 2 == 0; i += 2) {
            if ("--to".equals(args.get(i)) && room == null) {
                room = args.get(i + 1);
            } else if ("--shown".equals(args.get(i)) && shown == null) {
                shown = Path.of(args.get(i + 1));
            } else if ("--mention".equals(args.get(i))
                    && SendService.USER_ID.matcher(args.get(i + 1)).matches()
                    && args.get(i + 1).getBytes(StandardCharsets.UTF_8).length
                            <= SendService.MAX_ID_BYTES) {
                mentions.add(args.get(i + 1));
            } else {
                wrong = true;
                break;
            }
        }
        if (room == null || wrong) {
            throw new Failure(
                    Exit.USAGE,
                    "usage: send <file> <sig> --to <!room-id | @user:server> [--shown <file>]"
                            + " [--mention <@user:server>]...");
        }
        if (!(SendService.USER_ID.matcher(room).matches()
                        || SendService.ROOM_ID.matcher(room).matches())
                || room.getBytes(StandardCharsets.UTF_8).length > SendService.MAX_ID_BYTES) {
            throw new Failure(
                    Exit.USAGE,
                    "--to must be a room id, starting with '!', or a person's user id, starting with"
                            + " '@', not '"
                            + room
                            + "'");
        }
        return new SendService.Request(
                Path.of(args.get(0)), Path.of(args.get(1)), shown, room, mentions, central);
    }
}
