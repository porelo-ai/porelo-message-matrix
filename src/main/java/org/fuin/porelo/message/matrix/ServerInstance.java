package org.fuin.porelo.message.matrix;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The server a project's accepted settings point at, which Porelo keeps a provisioning account per:
 * one value for one server, however its address is spelled, and a different one for another server,
 * so no setup is handed another server's account. This machine's homeserver behind its gate is
 * {@code own}, whether the settings name no homeserver or its client socket; another Unix socket is
 * {@code unix:<path>}; a gate under {@code .localhost} is {@code http://<host>:<port><path>} with
 * the host in lower case and port 80 written out where none is named. A value over 128 characters
 * is named by {@code sha256:} and the hex digest of that form, so Porelo can keep it under a short
 * name.
 */
final class ServerInstance {

    /**
     * This machine's homeserver behind its gate. Porelo finds an account's secrets by this name, so
     * another one would lock every account kept under it out of the homeserver.
     */
    static final String OWN = "own";

    /** The longest value Porelo takes. */
    private static final int MAX_LENGTH = 128;

    private static final int HTTP_PORT = 80;

    private ServerInstance() {}

    /**
     * Returns the server a draft points at.
     *
     * @param homeserver The project's homeserver as {@link Config#homeserver} accepted it, or
     *     {@code null} for this machine's, behind its gate.
     * @return The server's value, 1 to 128 characters with no control character.
     */
    static String of(final @Nullable URI homeserver) {
        if (homeserver == null) {
            return OWN;
        }
        final String spelled = spelled(homeserver);
        if (spelled.equals("unix:" + Describe.CLIENT_SOCKET)) {
            return OWN;
        }
        return spelled.length() <= MAX_LENGTH && printable(spelled) ? spelled : digest(spelled);
    }

    private static String spelled(final URI homeserver) {
        final String scheme = homeserver.getScheme().toLowerCase(Locale.ROOT);
        if ("unix".equals(scheme)) {
            return "unix:" + homeserver.getRawPath();
        }
        final int port = homeserver.getPort() >= 0 ? homeserver.getPort() : HTTP_PORT;
        final String path = homeserver.getRawPath();
        return scheme
                + "://"
                + homeserver.getHost().toLowerCase(Locale.ROOT)
                + ":"
                + port
                + (path == null || path.isEmpty() ? "/" : path);
    }

    private static boolean printable(final String value) {
        return value.chars().allMatch(c -> c >= 0x20 && c != 0x7f);
    }

    private static String digest(final String value) {
        try {
            return "sha256:"
                    + HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Every Java runtime has SHA-256", ex);
        }
    }
}
