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
import java.time.Duration;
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

    /** A restore of a database of some weeks, with the image pulled already, takes seconds. */
    private static final Duration RUN_TIMEOUT = Duration.ofSeconds(300);

    /** Past the unit's own start limit of 300 s, so systemd's words for a slow start come first. */
    private static final Duration SYSTEMCTL_TIMEOUT = Duration.ofSeconds(360);

    /**
     * Runs podman in {@code session} with {@code secrets} beside the session's environment,
     * answering how it ended in its own words, with {@code withheld} replaced.
     */
    static Ran podman(
            final UserSession session,
            final List<String> args,
            final Map<String, String> secrets,
            final List<String> withheld)
            throws Failure {
        return podman(session, args, secrets, withheld, Limits.machines(RUN_TIMEOUT));
    }

    /** As {@link #podman(UserSession, List, Map, List)}, ended after {@code limit}. */
    static Ran podman(
            final UserSession session,
            final List<String> args,
            final Map<String, String> secrets,
            final List<String> withheld,
            final Duration limit)
            throws Failure {
        final List<String> command = new ArrayList<>(List.of("podman"));
        command.addAll(args);
        return session.run(command, secrets, limit, withheld);
    }

    /** How long the homeserver's own run may take, by the factor of the machines' limits. */
    static Duration runLimit() {
        return Limits.machines(RUN_TIMEOUT);
    }

    /**
     * {@code systemctl --user} changing the unit, answering how it ended in its own words, with
     * {@code withheld} replaced.
     */
    static Ran systemctlChange(
            final UserSession session, final List<String> withheld, final String... args)
            throws Failure {
        final List<String> command = new ArrayList<>(List.of("systemctl", "--user"));
        command.addAll(List.of(args));
        return session.run(command, Map.of(), Limits.machines(SYSTEMCTL_TIMEOUT), withheld);
    }

    /**
     * What {@code systemctl --user} answers to a question about the unit; a failure carries its
     * exit code and its own words, with {@code withheld} replaced.
     */
    static String systemctlRead(
            final UserSession session, final List<String> withheld, final String... args)
            throws Failure {
        final List<String> command = new ArrayList<>(List.of("systemctl", "--user"));
        command.addAll(List.of(args));
        return session.read(command, Limits.machines(RUN_TIMEOUT), withheld);
    }
}
