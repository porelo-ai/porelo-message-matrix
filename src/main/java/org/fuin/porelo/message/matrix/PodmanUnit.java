package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The homeserver as the package installs it: the user unit {@code porelo-matrix-homeserver}, asked
 * through {@code systemctl --user}, and its container, database and image, asked through podman.
 */
final class PodmanUnit implements Unit {

    /** The image as the unit names it: by digest, so a run of its own is the same version. */
    private static final Pattern IMAGE = Pattern.compile("\\S+@sha256:[0-9a-f]{64}");

    /** A container stopped at once and removed takes seconds. */
    private static final Duration REMOVAL_TIMEOUT = Duration.ofSeconds(30);

    private static final Duration DIAGNOSTIC_TIMEOUT = Duration.ofSeconds(3);

    private static final Duration CLEANUP_RESERVE = Duration.ofMillis(100);

    private static final int OUTPUT_LIMIT = 1024 * 1024;

    /** Why the last log read gave nothing, in the transport's own words; null while none failed. */
    private volatile @Nullable String unreadableLog;

    static final int MESSAGE_LIMIT = 4096;

    private final Map<String, String> env;

    private final RootControl rootControl;

    PodmanUnit(final Map<String, String> env) {
        this(env, PodmanUnit::requireRootControl);
    }

    PodmanUnit(final Map<String, String> env, final RootControl rootControl) {
        this.env = env;
        this.rootControl = rootControl;
    }

    /** The account's session as the verb was given it, asked anew at every launch. */
    private UserSession session() throws Failure {
        return UserSession.of(env);
    }

    /** Verifies the ownership and permissions of a diagnostic session launcher's path. */
    @FunctionalInterface
    interface RootControl {
        /** Refuses a path whose file or directories can be replaced by an untrusted account. */
        void require(Path path) throws IOException;
    }

    @Override
    public boolean installed() throws Failure {
        // systemctl answers "not-found" with 0 for a unit not installed: any other exit is a
        // failure.
        return LocalHomeserver.systemctlRead(
                        session(),
                        withheld(List.of()),
                        "show",
                        LocalHomeserver.UNIT,
                        "-p",
                        "LoadState",
                        "--value")
                .strip()
                .equals("loaded");
    }

    @Override
    public boolean active() throws Failure {
        return LocalHomeserver.systemctl(session(), "is-active", "-q", LocalHomeserver.UNIT)
                .isPresent();
    }

    @Override
    public String state() {
        final String[] why = {""};
        final Optional<String> read =
                diagnostic(
                        List.of(
                                "systemctl",
                                "--user",
                                "show",
                                LocalHomeserver.UNIT,
                                "-p",
                                "ActiveState",
                                "--value"),
                        String::strip,
                        reason -> why[0] = reason);
        return read.filter(
                        state ->
                                Set.of(
                                                "active",
                                                "failed",
                                                "inactive",
                                                "activating",
                                                "deactivating",
                                                "reloading",
                                                "maintenance",
                                                "refreshing")
                                        .contains(state))
                .orElseGet(
                        () ->
                                "unknown: "
                                        + (read.isPresent()
                                                ? "systemctl answered no state it has"
                                                : why[0]));
    }

    @Override
    public Optional<String> unreadableLog() {
        return Optional.ofNullable(unreadableLog);
    }

    @Override
    public List<String> recentLog() {
        unreadableLog = null;
        // The detached container is removed on exit; its journal survives it.
        return diagnostic(
                        List.of(
                                "journalctl",
                                "--user",
                                "-u",
                                LocalHomeserver.UNIT + ".service",
                                "-n",
                                "200",
                                "-o",
                                "json"),
                        PodmanUnit::journalMessages,
                        reason -> unreadableLog = reason)
                .orElse(List.of());
    }

    private static List<String> journalMessages(final String output) {
        final List<String> messages = new ArrayList<>();
        try {
            for (final String record : output.lines().toList()) {
                if (Thread.currentThread().isInterrupted()) {
                    return List.of();
                }
                if (record.isBlank()) {
                    continue;
                }
                final JsonNode entry =
                        MatrixClient.JSON
                                .reader()
                                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                                .readTree(record);
                if (!entry.isObject()) {
                    throw new Unparsable();
                }
                final JsonNode field = entry.path("MESSAGE");
                // A field given more than once in an entry is an array of its values.
                final List<JsonNode> values = new ArrayList<>();
                field.forEach(values::add);
                final boolean repeated =
                        field.isArray() && values.stream().anyMatch(value -> !value.isNumber());
                for (final JsonNode value : repeated ? values : List.of(field)) {
                    journalValue(value).ifPresent(messages::add);
                }
            }
            return List.copyOf(messages);
        } catch (final IOException ex) {
            throw new Unparsable();
        }
    }

    /**
     * One value of a journal field: text, or its raw bytes as numbers; nothing when journalctl left
     * it out as over 4096 bytes (null) or it is over {@link #MESSAGE_LIMIT}.
     */
    private static Optional<String> journalValue(final JsonNode value) {
        if (value.isMissingNode() || value.isNull()) {
            return Optional.empty();
        }
        final String text;
        if (value.isTextual()) {
            text = value.textValue();
        } else if (value.isArray()) {
            if (value.size() > MESSAGE_LIMIT * 4) {
                return Optional.empty();
            }
            final byte[] bytes = new byte[value.size()];
            for (int index = 0; index < bytes.length; index++) {
                final JsonNode element = value.path(index);
                if (!element.isIntegralNumber()
                        || !element.canConvertToInt()
                        || element.intValue() < 0
                        || element.intValue() > 255) {
                    throw new Unparsable();
                }
                bytes[index] = (byte) element.intValue();
            }
            text = new String(bytes, StandardCharsets.UTF_8);
        } else {
            throw new Unparsable();
        }
        return text.length() <= MESSAGE_LIMIT ? Optional.of(text) : Optional.empty();
    }

    private String notAnswered(final String tool) {
        return tool
                + " did not answer within "
                + Limits.machines(DIAGNOSTIC_TIMEOUT).toSeconds()
                + " s";
    }

    /**
     * Journal output that is not the journal's JSON: the whole read is dropped, and that is said.
     */
    private static final class Unparsable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unparsable() {
            super(null, null, false, false);
        }
    }

    /** A diagnostic's output over its limit: the whole read is dropped, and that is said. */
    private static final class Oversized extends IOException {
        private static final long serialVersionUID = 1L;
    }

    /**
     * What {@code command} answered, parsed, or nothing; then {@code unread} is told why in the
     * transport's own words, never the tool's, which may repeat a secret.
     */
    private <T> Optional<T> diagnostic(
            final List<String> command,
            final Function<String, T> parse,
            final Consumer<String> unread) {
        final String tool = command.getFirst();
        final Process process;
        final List<String> invocation;
        try {
            // Found on the session's PATH here, so a missing tool is said, not setsid's failure.
            final List<String> resolved = session().command(command).command();
            try {
                invocation = diagnosticCommand(resolved, Path.of("/usr/bin/setsid"), rootControl);
            } catch (final IOException ex) {
                unread.accept(
                        "the session launcher /usr/bin/setsid is refused: not root's, or not executable");
                return Optional.empty();
            }
            process =
                    session()
                            .command(invocation)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
        } catch (final Failure ex) {
            // Names XDG_RUNTIME_DIR or the program not on the PATH: no secret.
            unread.accept(ex.getMessage());
            return Optional.empty();
        } catch (final IOException ex) {
            // The JDK's text names the path the session's PATH gave: the transport's words only.
            unread.accept(tool + " could not be started");
            return Optional.empty();
        }
        final long deadline = System.nanoTime() + Limits.machines(DIAGNOSTIC_TIMEOUT).toNanos();
        final long workDeadline = deadline - CLEANUP_RESERVE.toNanos();
        final Set<ProcessHandle> descendants = new LinkedHashSet<>();
        final FutureTask<T> output =
                new FutureTask<>(
                        () -> {
                            try (var input = process.getInputStream()) {
                                // One overflow byte distinguishes an exact-limit read from excess.
                                final byte[] bytes = input.readNBytes(OUTPUT_LIMIT + 1);
                                if (bytes.length > OUTPUT_LIMIT) {
                                    throw new Oversized();
                                }
                                return parse.apply(new String(bytes, StandardCharsets.UTF_8));
                            }
                        });
        // A child can inherit stdout, so the caller must be free to abandon this reader.
        Thread.ofPlatform().daemon().name("homeserver-diagnostic").start(output);
        try {
            process.getOutputStream().close();
            while (process.isAlive()) {
                descendants.addAll(process.descendants().toList());
                final long remaining = workDeadline - System.nanoTime();
                if (remaining <= 0) {
                    unread.accept(notAnswered(tool));
                    return Optional.empty();
                }
                process.waitFor(
                        Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)),
                        TimeUnit.NANOSECONDS);
            }
            if (process.exitValue() != 0) {
                unread.accept(tool + " exited " + process.exitValue());
                return Optional.empty();
            }
            return Optional.of(
                    output.get(
                            Math.max(0, workDeadline - System.nanoTime()), TimeUnit.NANOSECONDS));
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            unread.accept(tool + " was interrupted");
            return Optional.empty();
        } catch (final TimeoutException ex) {
            unread.accept(notAnswered(tool));
            return Optional.empty();
        } catch (final IOException | ExecutionException ex) {
            unread.accept(
                    switch (ex.getCause()) {
                        case Oversized oversized -> tool + " wrote more than 1 MiB";
                        case Unparsable unparsable -> tool + "'s output could not be parsed";
                        case null, default -> tool + "'s output could not be read";
                    });
            return Optional.empty();
        } finally {
            if (invocation.size() > command.size()) {
                final List<ProcessHandle> members = groupMembers(process.pid());
                descendants.addAll(members);
                members.forEach(ProcessHandle::destroyForcibly);
            }
            descendants.addAll(process.descendants().toList());
            List.copyOf(descendants).reversed().forEach(ProcessHandle::destroyForcibly);
            // Process.destroyForcibly also closes streams and can wait for the blocked reader.
            process.toHandle().destroyForcibly();
            output.cancel(true);
            descendants.add(process.toHandle());
            for (final ProcessHandle child : descendants) {
                try {
                    child.onExit()
                            .get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (final InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (final ExecutionException | TimeoutException ex) {
                    break;
                }
            }
        }
    }

    static List<String> diagnosticCommand(final List<String> command, final Path launcher)
            throws IOException {
        return diagnosticCommand(command, launcher, PodmanUnit::requireRootControl);
    }

    private static List<String> diagnosticCommand(
            final List<String> command, final Path launcher, final RootControl rootControl)
            throws IOException {
        if (Files.notExists(launcher)) {
            return command;
        }
        rootControl.require(launcher);
        rootControl.require(launcher.toRealPath());
        if (!Files.isRegularFile(launcher) || !Files.isExecutable(launcher)) {
            throw new IOException("the diagnostic session launcher is not executable: " + launcher);
        }
        final List<String> invocation = new ArrayList<>(command);
        invocation.addFirst(launcher.toString());
        return invocation;
    }

    private static void requireRootControl(final Path path) throws IOException {
        for (@Nullable Path part = path; part != null; part = part.getParent()) {
            final int owner = (int) Files.getAttribute(part, "unix:uid");
            final int mode = (int) Files.getAttribute(part, "unix:mode");
            if (owner != 0 || (mode & 0022) != 0) {
                throw new IOException(
                        "the diagnostic session launcher must be root-owned and protected: "
                                + part);
            }
        }
    }

    private static List<ProcessHandle> groupMembers(final long group) {
        try (var processes = ProcessHandle.allProcesses()) {
            return processes.filter(process -> inGroup(process.pid(), group)).toList();
        }
    }

    private static boolean inGroup(final long pid, final long group) {
        try {
            final String stat = Files.readString(Path.of("/proc", Long.toString(pid), "stat"));
            final String[] fields = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
            return fields.length >= 3 && Long.parseLong(fields[2]) == group;
        } catch (final IOException | NumberFormatException ex) {
            // A process may exit between enumeration and reading its group.
            return false;
        }
    }

    @Override
    public void start() throws Failure {
        // Enabled, not only started: it then comes back after a boot without anybody logging in.
        final Ran ran =
                LocalHomeserver.systemctlChange(
                        session(), withheld(List.of()), "enable", "--now", LocalHomeserver.UNIT);
        if (!ran.ok()) {
            throw new Failure(
                    Exit.CONFIG,
                    "systemctl --user enable --now "
                            + LocalHomeserver.UNIT
                            + " failed, "
                            + ran.failure());
        }
    }

    @Override
    public void stop() throws Failure {
        final Ran ran =
                LocalHomeserver.systemctlChange(
                        session(), withheld(List.of()), "stop", LocalHomeserver.UNIT);
        if (!ran.ok()) {
            throw new Failure(
                    Exit.CONFIG,
                    "systemctl --user stop " + LocalHomeserver.UNIT + " failed, " + ran.failure());
        }
    }

    @Override
    public boolean hasDatabase() throws Failure {
        return LocalHomeserver.podman(
                        session(),
                        List.of("volume", "exists", LocalHomeserver.VOLUME),
                        Map.of(),
                        withheld(List.of()))
                .ok();
    }

    @Override
    public void removeDatabase() throws Failure {
        final Ran ran =
                LocalHomeserver.podman(
                        session(),
                        List.of("volume", "rm", "-f", LocalHomeserver.VOLUME),
                        Map.of(),
                        withheld(List.of()));
        if (!ran.ok()) {
            throw new Failure(
                    Exit.CONFIG,
                    "the podman volume "
                            + LocalHomeserver.VOLUME
                            + " could not be removed: podman "
                            + ran.failure());
        }
    }

    @Override
    public void signalBackup() throws Failure {
        // The unit's own container, by the id podman gave it, never by its name.
        final @Nullable Path cid = LocalHomeserver.cidFile(env);
        if (cid == null || !Files.isRegularFile(cid)) {
            throw new Failure(
                    Exit.TEMPORARY, "the homeserver " + LocalHomeserver.UNIT + " is not running");
        }
        final Ran ran =
                LocalHomeserver.podman(
                        session(),
                        List.of("kill", "--signal", "USR2", "--cidfile=" + cid),
                        Map.of(),
                        withheld(List.of()));
        if (!ran.ok()) {
            throw new Failure(
                    Exit.TEMPORARY,
                    "the homeserver "
                            + LocalHomeserver.UNIT
                            + " could not be asked for a backup: podman "
                            + ran.failure());
        }
    }

    @Override
    public Ran runOnce(
            final List<String> args, final Map<String, String> secrets, final List<String> withheld)
            throws Failure {
        return runOnce(args, secrets, withheld, LocalHomeserver.runLimit());
    }

    /** As {@link #runOnce(List, Map, List)}, ended after {@code limit}. */
    Ran runOnce(
            final List<String> args,
            final Map<String, String> secrets,
            final List<String> withheld,
            final Duration limit)
            throws Failure {
        final List<String> secret = new ArrayList<>(withheld);
        secret.addAll(secrets.values());
        final UserSession session = session();
        final List<String> run =
                new ArrayList<>(
                        command(
                                HomeserverConf.serverName(
                                        HomeserverConf.directory(env).resolve("homeserver.conf")),
                                Keep.backups(env),
                                image(),
                                args,
                                secrets.keySet()));
        // The session's own runtime folder: podman writes the id there, and nobody else can.
        final Path cid =
                Path.of(
                        Objects.requireNonNull(env.get("XDG_RUNTIME_DIR")),
                        "porelo-matrix-run-" + UUID.randomUUID() + ".cid");
        run.add(1, "--cidfile=" + cid);
        try {
            return LocalHomeserver.podman(session, run, secrets, withheld(secret), limit);
        } catch (final Failure failure) {
            if (failure.exitCode() != Exit.TEMPORARY) {
                throw failure;
            }
            // Ending the podman client leaves the container running on the database the unit
            // starts on next.
            // An interrupt would end the removal too: it waits until the container is gone.
            final boolean interrupted = Thread.interrupted();
            String outcome;
            try {
                final Ran removed =
                        LocalHomeserver.podman(
                                session,
                                List.of("rm", "-f", "-i", "--time", "0", "--cidfile=" + cid),
                                Map.of(),
                                withheld(secret),
                                Limits.machines(REMOVAL_TIMEOUT));
                outcome =
                        removed.ok()
                                ? "its container is gone"
                                : "its container could not be removed: podman " + removed.failure();
            } catch (final Failure removal) {
                outcome = "its container could not be removed: " + removal.getMessage();
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            throw new Failure(Exit.TEMPORARY, failure.getMessage() + "; " + outcome, failure);
        } finally {
            try {
                Files.deleteIfExists(cid);
            } catch (final IOException ex) {
                // Only an id in the session's runtime folder, which goes with the session.
            }
        }
    }

    /**
     * The run's podman arguments. A secret is named, never given: podman takes its value from its
     * own environment, so it is on no command line.
     */
    static List<String> command(
            final String serverName,
            final Path backups,
            final String image,
            final List<String> args,
            final Set<String> secretNames) {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "run",
                                "--rm",
                                // Its output may repeat a secret: kept out of the journal too.
                                "--log-driver=none",
                                "-e",
                                "TUWUNEL_SERVER_NAME=" + serverName,
                                "-e",
                                "TUWUNEL_DATABASE_PATH=/data",
                                "-e",
                                "TUWUNEL_DATABASE_BACKUP_PATH=/backup",
                                "-e",
                                "TUWUNEL_ALLOW_FEDERATION=false",
                                "-e",
                                "TUWUNEL_ALLOW_REGISTRATION=false"));
        command.addAll(HomeserverBounds.PODMAN_FLAGS);
        HomeserverBounds.SETTINGS.forEach(
                (key, value) -> {
                    command.add("-e");
                    command.add(key + "=" + value);
                });
        for (final String name : new TreeSet<>(secretNames)) {
            command.add("-e");
            command.add(name);
        }
        command.addAll(
                List.of(
                        "-v",
                        LocalHomeserver.VOLUME + ":/data",
                        "-v",
                        backups + ":/backup:Z",
                        image));
        command.addAll(args);
        return command;
    }

    /** The image the installed unit runs, read from the unit itself. */
    private String image() throws Failure {
        final String unit =
                LocalHomeserver.systemctlRead(
                        session(), withheld(List.of()), "cat", LocalHomeserver.UNIT);
        final Set<String> images = new TreeSet<>();
        final Matcher m = IMAGE.matcher(unit);
        while (m.find()) {
            images.add(m.group());
        }
        if (images.size() != 1) {
            throw new Failure(
                    Exit.CONFIG,
                    "the unit "
                            + LocalHomeserver.UNIT
                            + " names "
                            + images.size()
                            + " images by digest, not one: "
                            + images);
        }
        return images.iterator().next();
    }

    private List<String> withheld(final java.util.Collection<String> more) throws Failure {
        return UserSession.withheld(env, more);
    }
}
