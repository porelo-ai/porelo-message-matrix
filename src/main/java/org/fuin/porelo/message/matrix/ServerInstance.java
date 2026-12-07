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
 * so no setup is handed another server's account. The account's own homeserver is {@code own}; a
 * Unix socket is {@code unix:<path>}; an http or https server is {@code
 * <scheme>://<host>:<port><path>} with the host in lower case and the scheme's default port written
 * out. A value over 128 characters is named by {@code sha256:} and the hex digest of that form, so
 * Porelo can keep it under a short name.
 */
final class ServerInstance {

    /** What the account's own homeserver is named by, which no address can spell. */
    static final String OWN = "own";

    /** The longest value Porelo takes. */
    private static final int MAX_LENGTH = 128;

    private static final int HTTPS_PORT = 443;
    private static final int HTTP_PORT = 80;

    private ServerInstance() {}

    /**
     * Returns the server a draft points at.
     *
     * @param homeserver The project's homeserver as {@link Config#homeserver} accepted it, or
     *     {@code null} for the account's own.
     * @return The server's value, 1 to 128 characters with no control character.
     */
    static String of(final @Nullable URI homeserver) {
        if (homeserver == null) {
            return OWN;
        }
        final String spelled = spelled(homeserver);
        return spelled.length() <= MAX_LENGTH && printable(spelled) ? spelled : digest(spelled);
    }

    private static String spelled(final URI homeserver) {
        final String scheme = homeserver.getScheme().toLowerCase(Locale.ROOT);
        if ("unix".equals(scheme)) {
            return "unix:" + homeserver.getRawPath();
        }
        final int port =
                homeserver.getPort() >= 0
                        ? homeserver.getPort()
                        : "https".equals(scheme) ? HTTPS_PORT : HTTP_PORT;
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
