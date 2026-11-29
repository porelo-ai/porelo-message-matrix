package org.fuin.porelo.message.matrix;

import org.jspecify.annotations.Nullable;

/**
 * The homeserver's provisioning account, {@value #ADMIN}: the first registered, so its
 * administrator, by which the transport makes and checks rooms and accounts.
 */
final class Administrator {

    /** The provisioning account's local part. */
    static final String ADMIN = "porelo";

    /**
     * The administrator of a homeserver just restored from a copy, taken back since Porelo's vault
     * did not come with it; none where the homeserver was not restored.
     */
    @FunctionalInterface
    interface Retake {

        Accounts.@Nullable Session retake() throws Failure;
    }

    private Administrator() {}

    /**
     * The provisioning account: the one Porelo holds, the first one registered now, or - on the
     * account's own homeserver just restored from a copy, whose vault did not come with it - the
     * restored one taken back. Never a second.
     */
    static Accounts.Session session(
            final MatrixClient nobody,
            final @Nullable String heldToken,
            final String registrationToken,
            final Retake retake)
            throws Failure {
        if (heldToken != null && !heldToken.isBlank()) {
            return new Accounts.Session(id(nobody, nobody.as(heldToken)), heldToken);
        }
        if (!Accounts.available(nobody, ADMIN)) {
            final Accounts.Session retaken = retake.retake();
            if (retaken != null) {
                return retaken;
            }
            // Which token was lost cannot be told from here, and a second administrator is not what
            // was meant.
            throw new Failure(
                    Exit.CONFIG,
                    "the homeserver's provisioning account '"
                            + ADMIN
                            + "' exists, but Porelo"
                            + " holds no token for it");
        }
        return Accounts.register(nobody, ADMIN, Accounts.password(), registrationToken);
    }

    /**
     * Whose the provisioning token Porelo holds is. A token the homeserver does not know, while no
     * {@code @porelo} exists there, means the homeserver's database was made anew since setup: said
     * as that, since what Porelo and poll keep from before has to go, and guessing past it would
     * lose messages.
     */
    static String id(final MatrixClient nobody, final MatrixClient admin) throws Failure {
        try {
            return Accounts.whoami(admin);
        } catch (final Failure failure) {
            // A homeserver that does not answer says nothing about the token.
            if (failure.exitCode() == Exit.TEMPORARY) {
                throw failure;
            }
            if (failure.exitCode() == Exit.NOT_PERMITTED && Accounts.available(nobody, ADMIN)) {
                throw new Failure(
                        Exit.CONFIG,
                        "the homeserver "
                                + nobody.config().homeserver()
                                + " was reset: its"
                                + " provisioning account '"
                                + ADMIN
                                + "' is gone, and the token Porelo holds belongs to it. Remove"
                                + " what Porelo keeps from this transport's setup - its account and every project's secrets - and"
                                + " this account's poll positions, then set up again",
                        failure);
            }
            throw new Failure(
                    Exit.CONFIG,
                    "the provisioning account's token Porelo holds is not valid on "
                            + nobody.config().homeserver()
                            + ": "
                            + failure.getMessage(),
                    failure);
        }
    }
}
