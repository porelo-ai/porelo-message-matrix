package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * {@code homeserver-token}: makes the local homeserver's registration token once, before its first
 * start, writes its environment file before every start, and reads the token back for its callers.
 * Run before every start, it also ends the wait of a port {@code gate --prepare} closed. Not a verb
 * of Porelo's transport contract - the homeserver's unit runs it. The places come from the
 * account's environment; what is made there is {@link HomeserverTokenService}'s.
 */
final class HomeserverToken {

    static final String TLS_ENV = "tls.env";

    /** The token's file name, in its directory and at the place an earlier version kept it. */
    static final String NAME = "registration-token";

    private static final String TOKENS = "tokens";

    private HomeserverToken() {}

    static void run(final List<String> args, final Map<String, String> env) throws Failure {
        if (!args.isEmpty()) {
            throw new Failure(Exit.USAGE, "usage: homeserver-token");
        }
        new HomeserverTokenService(places(env)).prepare();
        // The homeserver starts from homeserver.conf as it now stands, so a port it closes is shut.
        GateFiles.started(env);
    }

    /** The places the environment names, each resolved only when the service first asks. */
    private static HomeserverTokenService.Places places(final Map<String, String> env) {
        return new HomeserverTokenService.Places() {
            @Override
            public Path backups() throws Failure {
                return Keep.backups(env);
            }

            @Override
            public Path token() throws Failure {
                return file(env);
            }

            @Override
            public Path home() throws Failure {
                return HomeserverConf.directory(env);
            }

            @Override
            public boolean gated() throws IOException, Failure {
                return GateFiles.enabled(env);
            }

            @Override
            public boolean namesRuntime() {
                return env.containsKey("XDG_RUNTIME_DIR");
            }

            @Override
            public Path runtime() throws Failure {
                return GateFiles.runtime(env);
            }
        };
    }

    /** The token the unit made before its first start, which only this account can read. */
    static String registrationToken(final Map<String, String> env) throws Failure {
        final Path file = file(env);
        try {
            final String token =
                    RegistrationTokenFile.firstToken(
                            Files.readString(file, StandardCharsets.US_ASCII));
            if (token.isEmpty()) {
                throw new Failure(Exit.CONFIG, file + " is empty");
            }
            return token;
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot read the homeserver's registration token "
                            + file
                            + ": "
                            + ex.getMessage(),
                    ex);
        }
    }

    /**
     * {@code $XDG_CONFIG_HOME/porelo/matrix/tokens/registration-token}, else under {@code
     * ~/.config}.
     */
    static Path file(final Map<String, String> env) throws Failure {
        return directory(env).resolve(NAME);
    }

    /**
     * The directory the unit mounts for the homeserver: the token file and nothing else of the
     * account's.
     */
    static Path directory(final Map<String, String> env) throws Failure {
        final String xdg = env.get("XDG_CONFIG_HOME");
        if (xdg != null && Path.of(xdg).isAbsolute()) {
            return Path.of(xdg, "porelo", "matrix", TOKENS);
        }
        final String home = env.get("HOME");
        if (home == null || !Path.of(home).isAbsolute()) {
            throw new Failure(
                    Exit.CONFIG,
                    "neither XDG_CONFIG_HOME nor HOME names an absolute directory for the token");
        }
        return Path.of(home, ".config", "porelo", "matrix", TOKENS);
    }
}
