package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A project's settings for this transport - what its project file says under {@code
 * mail.transports.matrix} - handed to a lifecycle verb as JSON on stdin. A key nobody knows stops
 * the verb rather than being ignored, since it would otherwise be a setting that silently does
 * nothing.
 */
record Settings(@Nullable URI homeserver) {

    static final Set<String> KEYS = Set.of("homeserver");

    static final String HOMESERVER_ONLY_FOR_A_CONVERSATION =
            "a homeserver in the settings is this machine's, behind its gate, and serves only a"
                    + " conversation (--conversation)";

    /**
     * A host's homeserver behind its gate, reached on a Unix socket or as a {@code *.localhost}: it
     * registers by the caller's login and is never handed a registration token.
     */
    boolean hosted() {
        return hosted(homeserver);
    }

    /** As {@link #hosted()}, for a homeserver's address. */
    static boolean hosted(final @Nullable URI homeserver) {
        return homeserver != null
                && ("unix".equals(homeserver.getScheme())
                        || (homeserver.getHost() != null
                                && homeserver
                                        .getHost()
                                        .toLowerCase(Locale.ROOT)
                                        .endsWith(".localhost")));
    }

    /**
     * These settings for a conversation, kept only behind the machine's gate: the one they name, or
     * the one at {@code socket} where they name no homeserver.
     */
    Settings behindTheGate(final Path socket) throws Failure {
        if (homeserver != null) {
            return this;
        }
        if (!Files.exists(socket)) {
            throw new Failure(
                    Exit.CONFIG,
                    "a conversation needs this machine's Matrix homeserver, and "
                            + socket
                            + " is not there: install the feature matrix");
        }
        return new Settings(URI.create("unix:" + socket));
    }

    static Settings read(final InputStream in) throws Failure {
        final JsonNode node;
        try {
            final byte[] bytes = in.readAllBytes();
            node =
                    bytes.length == 0
                            ? MatrixClient.JSON.createObjectNode()
                            : MatrixClient.JSON.readTree(bytes);
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "the project's settings on stdin are not JSON: " + ex.getMessage(),
                    ex);
        }
        if (node == null || node.isNull()) {
            return new Settings(null);
        }
        if (!node.isObject()) {
            throw new Failure(Exit.CONFIG, "the project's settings on stdin are not a JSON object");
        }
        for (final Map.Entry<String, JsonNode> entry : node.properties()) {
            if (!KEYS.contains(entry.getKey())) {
                throw new Failure(
                        Exit.CONFIG,
                        "the project's settings name '"
                                + entry.getKey()
                                + "', which this transport does not know");
            }
        }
        return new Settings(homeserver(node.path("homeserver")));
    }

    /**
     * The homeserver a project's settings name: only this machine's behind its gate, a Unix socket
     * or a name under {@code .localhost}.
     */
    static @Nullable URI homeserver(final JsonNode value) throws Failure {
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        final URI homeserver = Config.homeserver(value.asText(""), "the project's homeserver");
        if (!hosted(homeserver) || !oneSpelling(homeserver)) {
            throw new Failure(
                    Exit.CONFIG,
                    "the project's homeserver "
                            + Config.shown(homeserver)
                            + " is not this machine's behind its gate: name unix:<absolute path> or"
                            + " http://<name>.localhost[:<port>]");
        }
        return homeserver;
    }

    /** A gate's name under {@code .localhost}: labels of letters, digits and inner hyphens. */
    private static final Pattern GATE_NAME =
            Pattern.compile("([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+localhost");

    /** The highest port a listener can have. */
    private static final int MAX_PORT = 65_535;

    /**
     * Whether the gate is named the one way, so the server Porelo keeps an account per, and the
     * feature it holds, cannot be spelled twice: a socket path with no empty, {@code .} or {@code
     * ..} element and nothing escaped, or a gate's name with a port a listener can have and no
     * path.
     */
    private static boolean oneSpelling(final URI homeserver) {
        if ("unix".equals(homeserver.getScheme())) {
            final String path = homeserver.getPath();
            return path.equals(homeserver.getRawPath())
                    && Path.of(path).normalize().toString().equals(path);
        }
        final int port = homeserver.getPort();
        final String path = homeserver.getRawPath();
        return GATE_NAME.matcher(homeserver.getHost().toLowerCase(Locale.ROOT)).matches()
                && (port == -1 || (port > 0 && port <= MAX_PORT))
                && (path == null || path.isEmpty());
    }

    /**
     * The environment a verb acting as {@code token} on {@code homeserver} reads - complete, as
     * Porelo hands it back.
     */
    SequencedMap<String, String> environment(final URI homeserverUrl, final String token) {
        final SequencedMap<String, String> env = new LinkedHashMap<>();
        env.put(Config.HOMESERVER, homeserverUrl.toString());
        env.put(Config.ACCESS_TOKEN, token);
        // Empty unless a conversation account's: an inherited login must not make the account's own
        // homeserver's poll take it for a conversation's.
        env.put(Config.LOGIN, "");
        return env;
    }
}
