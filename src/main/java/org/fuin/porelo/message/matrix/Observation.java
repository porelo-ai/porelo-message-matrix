package org.fuin.porelo.message.matrix;

import org.fuin.porelo.forge.http.HttpObserver;

/**
 * Who is told of this run's requests to a homeserver. Held for the whole process, since one process
 * runs one verb; nobody until a verb that records opens its telemetry.
 */
final class Observation {

    private static volatile HttpObserver observer = HttpObserver.NONE;

    private Observation() {}

    static HttpObserver observer() {
        return observer;
    }

    /** Tells {@code given} of every request a client made from now on sends. */
    static void use(final HttpObserver given) {
        observer = given;
    }
}
