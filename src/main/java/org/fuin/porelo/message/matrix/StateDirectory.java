package org.fuin.porelo.message.matrix;

import java.nio.file.Path;
import java.util.Map;

/**
 * Where the transport keeps its state for an account - sync positions, locks, the names poll gave
 * messages - found by an entry point from the environment and resolved only when a use case first
 * needs it, so a failure to find it comes where it always came.
 */
@FunctionalInterface
interface StateDirectory {

    Path path() throws Failure;

    /**
     * {@code $XDG_STATE_HOME/porelo/transports/matrix}, or under {@code ~/.local/state} where it
     * names none.
     */
    static Path of(final Map<String, String> env) throws Failure {
        final String xdg = env.get("XDG_STATE_HOME");
        if (xdg != null && Path.of(xdg).isAbsolute()) {
            return Path.of(xdg, "porelo", "transports", "matrix");
        }
        final String home = env.get("HOME");
        if (home == null || !Path.of(home).isAbsolute()) {
            throw new Failure(
                    Exit.CONFIG,
                    "neither XDG_STATE_HOME nor HOME names an absolute directory for the sync position");
        }
        return Path.of(home, ".local", "state", "porelo", "transports", "matrix");
    }
}
