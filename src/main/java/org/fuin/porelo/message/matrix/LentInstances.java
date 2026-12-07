package org.fuin.porelo.message.matrix;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The credential instances a project's homeserver is named by in Porelo's records: where the token
 * lent to {@code setup} and {@code enroll} is held, and where a person's own credential for the
 * conversation is. One rule, read here alone: read one way by Porelo and another by the client that
 * connects, it would hand one server's token to the other. So only plain https and plain http on
 * this machine's loopback name one, each in the one spelling no client reads as another host; a
 * host's gate - a Unix socket or a name under {@code .localhost} - is lent nothing, since the
 * transport registers there without a token. Any other form names no instance, so nothing is lent.
 */
final class LentInstances {

    /** What a host's gate is named under. */
    private static final String GATE_SUFFIX = ".localhost";

    /** The port plain http goes to when the address names none. */
    private static final int HTTP_PORT = 80;

    /** Loopback as plain http may name it, as {@link Lifecycle#loopback} takes it. */
    private static final Pattern LOOPBACK = Pattern.compile("127\\.0\\.0\\.1|localhost|\\[::1\\]");

    /** A host name: labels of letters, digits and inner hyphens, with no trailing dot. */
    private static final Pattern NAME =
            Pattern.compile(
                    "[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*");

    /** An IPv4 address in dotted decimal with no leading zero, the one spelling of it. */
    private static final Pattern IPV4 =
            Pattern.compile(
                    "(?:(?:25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])\\.){3}"
                            + "(?:25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])");

    /** The highest port a listener can have. */
    private static final int MAX_PORT = 65_535;

    private LentInstances() {}

    /**
     * Returns the instance the registration token is lent from.
     *
     * @param homeserver The project's homeserver, as {@link Config#homeserver} accepted it.
     * @return {@code https://<host>/}, {@code http://<loopback>:<port>/}, or {@code null} for a
     *     host's gate.
     */
    static @Nullable String lent(final URI homeserver) {
        final String host = host(homeserver);
        if (host == null) {
            return null;
        }
        if ("http".equals(homeserver.getScheme())) {
            final int port = homeserver.getPort() < 0 ? HTTP_PORT : homeserver.getPort();
            return LOOPBACK.matcher(host).matches() ? "http://" + host + ":" + port + "/" : null;
        }
        return "https".equals(homeserver.getScheme()) && !gate(host)
                ? "https://" + host + "/"
                : null;
    }

    /**
     * Returns the instance a person's own credential for the conversation is held at: as {@link
     * #lent}, and for a host's gate reached by its https name that name, since the person's token
     * is used there.
     *
     * @param homeserver The project's homeserver, as {@link Config#homeserver} accepted it.
     * @return The instance, or {@code null} for a Unix socket or a gate on plain http.
     */
    static @Nullable String person(final URI homeserver) {
        final String lent = lent(homeserver);
        if (lent != null) {
            return lent;
        }
        final String host = host(homeserver);
        return host != null && "https".equals(homeserver.getScheme()) && gate(host)
                ? "https://" + host + "/"
                : null;
    }

    /**
     * The host in lower case, when it is spelled the one way: loopback as plain http names it, a
     * host name, or an IPv4 address in dotted decimal; none for a Unix socket, a port no listener
     * can have, an IPv6 literal other than {@code [::1]}, a trailing dot or an address with leading
     * zeros.
     */
    private static @Nullable String host(final URI homeserver) {
        final String host = homeserver.getHost();
        final int port = homeserver.getPort();
        if (host == null || "unix".equals(homeserver.getScheme()) || port == 0 || port > MAX_PORT) {
            return null;
        }
        final String lower = host.toLowerCase(Locale.ROOT);
        if (LOOPBACK.matcher(lower).matches()) {
            return lower;
        }
        if (!NAME.matcher(lower).matches()) {
            return null;
        }
        return lower.matches("[0-9.]+") && !IPV4.matcher(lower).matches() ? null : lower;
    }

    private static boolean gate(final String host) {
        return host.endsWith(GATE_SUFFIX);
    }
}
