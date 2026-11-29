package org.fuin.porelo.message.matrix;

import java.util.List;
import java.util.Map;

/**
 * {@code check}: whether the transport could work now - its configuration is complete, the
 * homeserver answers, and it accepts the token - sending nothing. The contract knows two answers,
 * usable or not, so every reason it is not becomes the one exit code, with the reason on stderr.
 */
final class Check {

    private Check() {}

    static void run(final List<String> args, final Map<String, String> env) throws Failure {
        if (!args.isEmpty()) {
            throw new Failure(CheckService.NOT_USABLE, "usage: check");
        }
        // The configuration and the client too: whatever keeps the transport from working is the
        // one answer.
        try {
            new CheckService(new MatrixClient(Config.from(env))).check();
        } catch (final Failure failure) {
            throw CheckService.notUsable(failure);
        }
    }
}
