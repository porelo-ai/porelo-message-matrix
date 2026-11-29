package org.fuin.porelo.message.matrix;

/**
 * Whether the transport could work now: the homeserver answers and accepts the token, and nothing
 * is sent. The contract knows two answers, usable or not, so every reason it is not fails with
 * {@link #NOT_USABLE}.
 */
final class CheckService {

    /** The one exit code of every reason the transport is not usable. */
    static final int NOT_USABLE = 2;

    private final MatrixClient client;

    CheckService(final MatrixClient client) {
        this.client = client;
    }

    void check() throws Failure {
        try {
            final String userId =
                    client.get("/_matrix/client/v3/account/whoami").path("user_id").asText("");
            if (userId.isEmpty()) {
                throw new Failure(
                        NOT_USABLE,
                        "the homeserver accepted the token but did not say whose it is");
            }
        } catch (final Failure failure) {
            throw notUsable(failure);
        }
    }

    /** Any failure as the one answer, its reason kept. */
    static Failure notUsable(final Failure failure) {
        return failure.exitCode() == NOT_USABLE
                ? failure
                : new Failure(
                        NOT_USABLE,
                        failure.getMessage() == null ? "not usable" : failure.getMessage(),
                        failure);
    }
}
