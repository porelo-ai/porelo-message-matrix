package org.fuin.porelo.message.matrix;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Where the homeserver is and the account's token, from the environment {@link Input} resolved -
 * the secrets Porelo handed on stdin, or the environment of a Porelo of the old way - never from an
 * argument, which every process on the machine can read.
 */
record Config(URI homeserver, String accessToken, @Nullable Path caFile, boolean verifyTls) {

    static final String HOMESERVER = "PORELO_MATRIX_HOMESERVER";

    static final String ACCESS_TOKEN = "PORELO_MATRIX_ACCESS_TOKEN";

    /** The provisioning account's token: handed only to the lifecycle verbs, never to poll. */
    static final String ADMIN_TOKEN = "PORELO_MATRIX_ADMIN_TOKEN";

    /**
     * The machine's secret on a central homeserver, from which every account's password there is
     * derived.
     */
    static final String MACHINE_SECRET = "PORELO_MATRIX_MACHINE_SECRET";

    /**
     * The person's login on a central homeserver, kept by setup for the verbs that follow, and in a
     * central account's secrets the mark that only a person's own account speaks as a person.
     */
    static final String LOGIN = "PORELO_MATRIX_LOGIN";

    /** A homeserver's registration token, for one that is not the account's own. */
    static final String REGISTRATION_TOKEN = "PORELO_MATRIX_REGISTRATION_TOKEN";

    /**
     * Certificates trusted besides the built-in authorities: an intranet's CA, or a self-signed
     * server's own.
     */
    static final String CA_FILE = "PORELO_MATRIX_CA_FILE";

    /** {@code off} switches certificate checking off - for development alone. */
    static final String TLS_VERIFY = "PORELO_MATRIX_TLS_VERIFY";

    static final String VERIFY_OFF_WARNING =
            "WARNING: "
                    + TLS_VERIFY
                    + "=off - the homeserver's certificate is not"
                    + " checked, and whoever answers in its place receives the access token. For development only.";

    static Config from(final Map<String, String> env) throws Failure {
        final String homeserver = env.get(HOMESERVER);
        final String token = env.get(ACCESS_TOKEN);
        if (homeserver == null || homeserver.isBlank()) {
            throw new Failure(Exit.CONFIG, HOMESERVER + " is not set");
        }
        if (token == null || token.isBlank()) {
            throw new Failure(Exit.CONFIG, ACCESS_TOKEN + " is not set");
        }
        final URI uri = homeserver(homeserver);
        final String verify = env.getOrDefault(TLS_VERIFY, "on");
        if (!"on".equals(verify) && !"off".equals(verify)) {
            throw new Failure(
                    Exit.CONFIG, TLS_VERIFY + " must be 'on' or 'off', not '" + verify + "'");
        }
        final String caFile = env.get(CA_FILE);
        if (caFile != null && !caFile.isBlank() && "off".equals(verify)) {
            // Which of the two was meant cannot be told, so neither is guessed.
            throw new Failure(
                    Exit.CONFIG,
                    CA_FILE + " and " + TLS_VERIFY + "=off contradict each other; set one");
        }
        return new Config(
                uri,
                token,
                caFile == null || caFile.isBlank() ? null : Path.of(caFile),
                "on".equals(verify));
    }

    /** The homeserver's URL as Porelo passes it in {@value #HOMESERVER}, held to the rule below. */
    static URI homeserver(final String homeserver) throws Failure {
        return homeserver(homeserver, HOMESERVER);
    }

    /**
     * The homeserver {@code setting} names: a Unix socket, https, or http on this machine's
     * loopback, with no user-info, query or fragment. A refusal names the setting and shows the URL
     * only as {@link #shown(URI)} does, since what was written may hold a credential.
     */
    static URI homeserver(final String text, final String setting) throws Failure {
        final URI uri;
        try {
            uri = new URI(text.endsWith("/") ? text.substring(0, text.length() - 1) : text);
        } catch (final URISyntaxException ex) {
            // Not kept as the cause: its own message quotes the text, which may hold a credential.
            throw new Failure(
                    Exit.CONFIG,
                    setting + " is not a URL: " + ex.getReason() + " at index " + ex.getIndex());
        }
        final String scheme = uri.getScheme();
        if ("unix".equals(scheme)) {
            return socket(uri, setting);
        }
        // A Matrix client's base URL never has them; a credential written there would travel along.
        if (uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new Failure(
                    Exit.CONFIG,
                    setting
                            + " must carry no user-info, query or fragment, which may hold a"
                            + " credential: "
                            + shown(uri));
        }
        if (!("http".equals(scheme) || "https".equals(scheme)) || uri.getHost() == null) {
            throw new Failure(
                    Exit.CONFIG,
                    setting
                            + " must be an http or https URL with a host, not '"
                            + shown(uri)
                            + "'");
        }
        // Tokens and passwords travel to it: in the clear only where they never leave this machine.
        if ("http".equals(scheme) && !Lifecycle.loopback(uri)) {
            throw new Failure(
                    Exit.CONFIG,
                    setting
                            + " "
                            + shown(uri)
                            + " is plain http on another host, where tokens and passwords would"
                            + " travel readable; use https, or http only on this machine's loopback");
        }
        return uri;
    }

    /**
     * A socket path has no URL authority, query, or fragment and never depends on the caller's
     * directory.
     */
    static URI socket(final URI uri, final String setting) throws Failure {
        final String path = uri.getPath();
        if (path == null
                || !path.startsWith("/")
                || uri.getRawAuthority() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || path.indexOf('\0') >= 0
                // The kernel keeps a socket's address in 108 bytes, its last one a zero.
                || path.getBytes(StandardCharsets.UTF_8).length > 107) {
            throw new Failure(
                    Exit.CONFIG, setting + " must name a Unix socket as unix:<absolute path>");
        }
        return uri;
    }

    /** The homeserver without user-info, query or fragment, any of which may carry a credential. */
    static String shown(final URI homeserver) {
        if ("unix".equals(homeserver.getScheme())) {
            return "unix:" + homeserver.getRawPath();
        }
        // Without a host the rest is no address, and may be a credential pasted in the wrong place.
        if (homeserver.getHost() == null) {
            return homeserver.getScheme() == null ? "(no URL)" : homeserver.getScheme() + ":";
        }
        return homeserver.getScheme()
                + "://"
                + homeserver.getHost()
                + (homeserver.getPort() < 0 ? "" : ":" + homeserver.getPort())
                + (homeserver.getRawPath() == null ? "" : homeserver.getRawPath());
    }

    @Override
    public String toString() {
        // A record prints every component by default, and this one holds a credential.
        return "Config[homeserver="
                + shown(homeserver)
                + ", caFile="
                + caFile
                + ", verifyTls="
                + verifyTls
                + "]";
    }
}
