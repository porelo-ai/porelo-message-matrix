package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** The account's homeserver configuration and its chosen loopback port. */
final class HomeserverConf {

    private HomeserverConf() {}

    static final String PORT = "PORELO_MATRIX_PORT";

    static final String SERVER_NAME = "PORELO_MATRIX_SERVER_NAME";

    /** The server name the unit gives the homeserver when its file names none. */
    private static final String DEFAULT_SERVER_NAME = "localhost";

    private static final int FIRST_PORT = 8008;

    private static final int LAST_PORT = 8099;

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

    /** The port in the file, or the first free one from 8008 on, written there so it stays. */
    static int port(final Path conf) throws Failure {
        final List<String> lines = new ArrayList<>();
        try {
            if (Files.exists(conf)) {
                lines.addAll(Files.readAllLines(conf, StandardCharsets.UTF_8));
            }
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot read " + conf + ": " + ex.getMessage(), ex);
        }
        for (final String line : lines) {
            if (line.strip().startsWith(PORT + "=")) {
                try {
                    return Integer.parseInt(line.strip().substring(PORT.length() + 1).strip());
                } catch (final NumberFormatException ex) {
                    throw new Failure(
                            Exit.CONFIG, conf + " names a port that is not a number: " + line, ex);
                }
            }
        }
        final int port = freePort();
        lines.add(PORT + "=" + port);
        try {
            final Path dir = conf.getParent();
            if (dir != null && !Files.isDirectory(dir)) {
                Files.createDirectories(
                        dir,
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
            }
            Files.write(
                    conf,
                    lines,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING);
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot write the homeserver's port to " + conf + ": " + ex.getMessage(),
                    ex);
        }
        return port;
    }

    /** Whether the file names the port already. */
    static boolean hasPort(final Path conf) throws Failure {
        try {
            return Files.exists(conf) && setting(conf, PORT) != null;
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot read " + conf + ": " + ex.getMessage(), ex);
        }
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

    private static int freePort() throws Failure {
        for (int port = FIRST_PORT; port <= LAST_PORT; port++) {
            try (ServerSocket socket = new ServerSocket()) {
                socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
                return port;
            } catch (final IOException ex) {
                // Taken - by another account's homeserver, say. The next one.
            }
        }
        throw new Failure(
                Exit.CONFIG, "no free loopback port between " + FIRST_PORT + " and " + LAST_PORT);
    }
}
