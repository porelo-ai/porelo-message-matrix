package org.fuin.porelo.message.matrix;

import java.util.function.Consumer;
import org.fuin.porelo.forge.http.Retry;

/**
 * Who is told of each failed try of a request that is tried again, and how the time until then
 * passes. Held for the whole process, since one process runs one verb; nobody until a verb runs.
 */
final class FailedTries {

    private static volatile Consumer<String> taker = line -> {};

    private static volatile Retry.Pause pause = Thread::sleep;

    private FailedTries() {}

    static void tell(final String line) {
        taker.accept(line);
    }

    /** Tells {@code given} of every failed try from now on. */
    static void use(final Consumer<String> given) {
        taker = given;
    }

    static Retry.Pause pause() {
        return pause;
    }

    /** Lets the time between two tries pass as {@code given} does, so a test need not wait. */
    static void pausing(final Retry.Pause given) {
        pause = given;
    }
}
