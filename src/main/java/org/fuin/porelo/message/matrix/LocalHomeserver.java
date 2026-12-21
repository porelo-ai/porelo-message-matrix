package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The machine's homeserver as its homeserver account runs it: the user unit of the package {@code
 * porelo-matrix-homeserver}, its volume and container, and the {@code systemctl --user} and {@code
 * podman} calls that back it up and restore it. No verb for a conversation starts it: the
 * homeserver account enables it, and only its own backup, restore and expel stop or start it.
 */
final class LocalHomeserver {

    static final String UNIT = "porelo-matrix-homeserver";

    /** The podman volume the unit keeps the database in, as the unit names it. */
    static final String VOLUME = "porelo-matrix-homeserver";

    private LocalHomeserver() {}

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
