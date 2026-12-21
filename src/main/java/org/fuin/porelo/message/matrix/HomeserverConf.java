package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** The homeserver account's configuration of its homeserver, as the unit reads it. */
final class HomeserverConf {

    private HomeserverConf() {}

    static final String PORT = "PORELO_MATRIX_PORT";

    static final String SERVER_NAME = "PORELO_MATRIX_SERVER_NAME";

    /** The server name the unit gives the homeserver when its file names none. */
    private static final String DEFAULT_SERVER_NAME = "localhost";

    static Path directory(final Map<String, String> env) throws Failure {
        return configHome(env).resolve("porelo").resolve("matrix");
    }

    /** {@code $XDG_CONFIG_HOME}, else {@code ~/.config}. */
    static Path configHome(final Map<String, String> env) throws Failure {
        final String xdg = env.get("XDG_CONFIG_HOME");
        if (xdg != null && Path.of(xdg).isAbsolute()) {
            return Path.of(xdg);
        }
        final String home = env.get("HOME");
        if (home == null || !Path.of(home).isAbsolute()) {
            throw new Failure(
                    Exit.CONFIG,
                    "neither XDG_CONFIG_HOME nor HOME names the account's configuration directory");
        }
        return Path.of(home, ".config");
    }

    /** The value a line {@code key=value} of the file gives, or null when none does. */
    static @Nullable String setting(final Path conf, final String key) throws IOException {
        for (final String line : Files.readAllLines(conf, StandardCharsets.UTF_8)) {
            if (line.strip().startsWith(key + "=")) {
                return line.strip().substring(key.length() + 1).strip();
            }
        }
        return null;
    }

    /** The server name the unit starts the homeserver with: the file's, else its default. */
    static String serverName(final Path conf) throws Failure {
        try {
            final @Nullable String name = Files.exists(conf) ? setting(conf, SERVER_NAME) : null;
            return name == null || name.isEmpty() ? DEFAULT_SERVER_NAME : name;
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot read " + conf + ": " + ex.getMessage(), ex);
        }
    }
}
