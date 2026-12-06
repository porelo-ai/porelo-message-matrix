package org.fuin.porelo.message.matrix;

/**
 * How a run of {@code podman} or {@code systemctl} ended: its exit code and the last lines it
 * wrote, bounded, with every secret it could have repeated replaced.
 *
 * @param exit the program's exit code
 * @param said the last lines of its output and errors, already bounded and scrubbed
 */
record Ran(int exit, String said) {

    /** Whether the program ended with 0. */
    boolean ok() {
        return exit == 0;
    }

    /** The program's own words for a failure, to stand beside the transport's. */
    String failure() {
        return said.isEmpty() ? "exited " + exit : "exited " + exit + ": " + said;
    }
}
