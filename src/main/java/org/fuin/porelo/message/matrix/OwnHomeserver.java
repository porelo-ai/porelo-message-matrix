package org.fuin.porelo.message.matrix;

import java.nio.file.Path;

/**
 * The account's own homeserver, as a lifecycle verb acts on it: its unit, its directories and its
 * registration token, and the transport's state beside it. The entry point makes it from the
 * account's environment, so a service that takes it reads none.
 */
interface OwnHomeserver {

    /** Installed, configured and running, as {@code setup} needs it. */
    LocalHomeserver.Running ensure() throws Failure;

    /** The registration token of the account's own homeserver. */
    String registrationToken() throws Failure;

    /** The whole homeserver taken away, with what the transport kept for it. */
    ClearReport clear() throws Failure;

    /** How its administrator is taken back after a restore; never on a homeserver elsewhere. */
    Administrator.Retake retaking(MatrixClient nobody);

    /** The transport's state directory, resolved when first asked. */
    Path stateDirectory() throws Failure;
}
