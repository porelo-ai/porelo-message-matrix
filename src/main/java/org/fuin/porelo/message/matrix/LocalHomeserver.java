package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.HomeserverConf.directory;
import static org.fuin.porelo.message.matrix.HomeserverConf.hasPort;
import static org.fuin.porelo.message.matrix.HomeserverConf.port;
import static org.fuin.porelo.message.matrix.ReadinessProbe.awaitUp;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The account's own homeserver: the user unit of the package {@code porelo-matrix-homeserver},
 * enabled so it comes back after a boot, on a loopback port chosen once and kept in {@code
 * homeserver.conf}.
 */
final class LocalHomeserver {

    static final String UNIT = "porelo-matrix-homeserver";

    /**
     * The podman volume the unit keeps the database in, and its container; as the unit names them.
     */
    static final String VOLUME = "porelo-matrix-homeserver";

    static final String CONTAINER = "matrix-homeserver";

    record Running(URI url, int port, String registrationToken) {

        /** Names the token only as set or blank: it lets anyone register accounts. */
        @Override
        public String toString() {
            return "Running[url="
                    + url
                    + ", port="
                    + port
                    + ", registrationToken="
                    + (registrationToken.isBlank() ? "blank" : "set")
                    + "]";
        }
    }

    private LocalHomeserver() {}

    static Running ensure(final Map<String, String> env, final Unit unit, final PrintStream err)
            throws Failure {
        final Path conf = directory(env).resolve("homeserver.conf");
        if (!unit.installed()) {
            throw new Failure(
                    Exit.CONFIG,
                    "the unit "
                            + UNIT
                            + " is not installed for this account: install the package"
                            + " porelo-matrix-homeserver, or name the project's homeserver");
        }
        // A homeserver started before its port was written runs on the unit's default, and one an
        // earlier version started mounts the token file, not its directory: stopped first, its
        // next start reads both where they are now, and the port is chosen with its own freed.
        if (unit.active() && (!hasPort(conf) || !Files.exists(HomeserverToken.file(env)))) {
            unit.stop();
        }
        final int port = port(conf);
        unit.start();
        final URI url = URI.create("http://127.0.0.1:" + port);
        awaitUp(url, env, unit, err);
        return new Running(url, port, HomeserverToken.registrationToken(env));
    }

    /**
     * Where the unit keeps the id of its container: {@code %t/%N.cid}, in the account's runtime
     * directory.
     */
    static @Nullable Path cidFile(final Map<String, String> env) {
        final String runtime = env.get("XDG_RUNTIME_DIR");
        return runtime == null || runtime.isBlank() ? null : Path.of(runtime, UNIT + ".cid");
    }

    /** Runs {@code systemctl --user} in {@code session}, answering its output when it succeeded. */
    static Optional<String> systemctl(final UserSession session, final String... args)
            throws Failure {
        final List<String> command = new ArrayList<>(List.of("systemctl", "--user"));
        command.addAll(List.of(args));
        try {
            final Process process = session.command(command).redirectErrorStream(true).start();
            final String output =
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return process.waitFor() == 0 ? Optional.of(output) : Optional.empty();
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot run systemctl --user: " + ex.getMessage(), ex);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Failure(Exit.TEMPORARY, "interrupted while running systemctl", ex);
        }
    }
}
