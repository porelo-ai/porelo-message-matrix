package org.fuin.porelo.message.matrix;

import java.util.List;
import java.util.Map;

/**
 * {@code read <reference>}: this account has read the message. No task touches Matrix: Porelo runs
 * it with the reading task's own token when that task's agent takes the message.
 */
final class Read {

    private Read() {}

    static void run(final List<String> args, final Config config, final Map<String, String> env)
            throws Failure {
        if (args.size() != 1) {
            throw new Failure(Exit.USAGE, "usage: read <reference>");
        }
        final String eventId = Reference.eventId(args.get(0), env);
        new ReadService(new MatrixClient(config)).read(eventId);
    }
}
