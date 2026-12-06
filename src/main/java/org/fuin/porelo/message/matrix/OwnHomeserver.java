package org.fuin.porelo.message.matrix;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Map;

/**
 * The account's own homeserver, as a lifecycle verb finds it from the account's environment: its
 * unit, its directories and its registration token, and the transport's state beside it. Its
 * progress goes to the caller's stderr, the secrets of the whole environment hidden there.
 */
final class OwnHomeserver {

    private final Map<String, String> env;

    private final Unit unit;

    private final PrintStream err;

    OwnHomeserver(final Map<String, String> env, final Unit unit, final PrintStream err) {
        this.env = Map.copyOf(env);
        this.unit = unit;
        this.err = err;
    }

    /** Installed, configured and running, as {@code setup} needs it. */
    LocalHomeserver.Running ensure() throws Failure {
        return LocalHomeserver.ensure(env, unit, err);
    }

    String registrationToken() throws Failure {
        return HomeserverToken.registrationToken(env);
    }

    /** The whole homeserver taken away, with what the transport kept for it. */
    ClearReport clear() throws Failure {
        return HomeserverClear.clear(env);
    }

    /** How its administrator is taken back after a restore; never on a homeserver elsewhere. */
    Administrator.Retake retaking(final MatrixClient nobody) {
        return Keep.retaking(nobody, env, unit, err);
    }

    /** The transport's state directory, resolved when first asked. */
    Path stateDirectory() throws Failure {
        return StateDirectory.of(env);
    }
}
