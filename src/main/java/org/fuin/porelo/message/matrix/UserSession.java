package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The account's user session, as the verb was given it: {@code systemctl --user} and podman reach
 * the machine's homeserver through it, in its homeserver account, so they start from the verb's
 * environment alone, never the one this process inherited. A verb given no session reaches no unit,
 * which keeps a test that runs a verb from stopping the machine's own homeserver.
 */
final class UserSession {

    /**
     * What a program needs to find its tools, its home and the account's user services, as Porelo
     * chooses them for a transport; the secrets laid over the verb's environment are not among
     * them.
     */
    static final List<String> PASSED =
            List.of(
                    "PATH",
                    "HOME",
                    "USER",
                    "LOGNAME",
                    "SHELL",
                    "LANG",
                    "LANGUAGE",
                    "LC_ALL",
                    "LC_CTYPE",
                    "LC_MESSAGES",
                    "TZ",
                    "TMPDIR",
                    "XDG_CONFIG_HOME",
                    "XDG_DATA_HOME",
                    "XDG_STATE_HOME",
                    "XDG_CACHE_HOME",
                    "XDG_RUNTIME_DIR",
                    "DBUS_SESSION_BUS_ADDRESS");

    private final Map<String, String> environment;

    private UserSession(final Map<String, String> environment) {
        this.environment = environment;
    }

    /** The session {@code env} names; refused (78) when it names none. */
    static UserSession of(final Map<String, String> env) throws Failure {
        final String runtime = env.get("XDG_RUNTIME_DIR");
        if (runtime == null || runtime.isBlank() || !Path.of(runtime).isAbsolute()) {
            throw new Failure(
                    Exit.CONFIG,
                    "the homeserver's unit needs the account's user session:"
                            + " XDG_RUNTIME_DIR is not set to an absolute path");
        }
        final Map<String, String> environment = new LinkedHashMap<>();
        for (final String name : PASSED) {
            final String value = env.get(name);
            if (value != null) {
                environment.put(name, value);
            }
        }
        return new UserSession(Map.copyOf(environment));
    }

    /**
     * {@code command} to start with this session's environment and nothing else; a bare program
     * name is looked up on the session's {@code PATH}, since the JDK would look on this process's.
     */
    ProcessBuilder command(final List<String> command) throws Failure {
        final List<String> resolved = new ArrayList<>(command);
        resolved.set(0, program(command.getFirst()));
        final ProcessBuilder builder = new ProcessBuilder(resolved);
        builder.environment().clear();
        builder.environment().putAll(environment);
        return builder;
    }

    /** The most of a run's output kept, from its end: a podman error is one or two lines. */
    static final int TAIL_BYTES = 2048;

    /** The most lines of a run's output kept, from its end. */
    static final int TAIL_LINES = 8;

    /**
     * Runs {@code command} in this session with {@code secrets} beside it in its environment, ended
     * after {@code limit}, and answers how it ended with the last of what it wrote; every value of
     * {@code withheld} is replaced in that, so a program that repeats a secret shows none.
     */
    Ran run(
            final List<String> command,
            final Map<String, String> secrets,
            final Duration limit,
            final List<String> withheld)
            throws Failure {
        final Tail tail = capture(command, secrets, limit, TAIL_BYTES, withheld);
        return new Ran(tail.exit(), tail.shown(withheld));
    }

    /**
     * Runs {@code command}, which holds no secret, in this session, ended after {@code limit}, and
     * answers all it wrote; a failure names the command, its exit code and the last of what it
     * wrote, with {@code withheld} replaced.
     */
    String read(final List<String> command, final Duration limit, final List<String> withheld)
            throws Failure {
        final Tail all = capture(command, Map.of(), limit, Integer.MAX_VALUE, withheld);
        if (all.exit() != 0) {
            final Ran ran = new Ran(all.exit(), all.last().shown(withheld));
            throw new Failure(Exit.CONFIG, String.join(" ", command) + " failed, " + ran.failure());
        }
        return all.text();
    }

    private Tail capture(
            final List<String> command,
            final Map<String, String> secrets,
            final Duration limit,
            final int keep,
            final List<String> withheld)
            throws Failure {
        final ProcessBuilder builder = command(command).redirectErrorStream(true);
        builder.environment().putAll(secrets);
        final Process process;
        try {
            process = builder.start();
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG, "cannot run " + command.getFirst() + ": " + ex.getMessage(), ex);
        }
        final FutureTask<Tail> output =
                new FutureTask<>(() -> Tail.of(process.getInputStream(), keep));
        Thread.ofVirtual().start(output);
        try {
            if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new Failure(
                        Exit.TEMPORARY,
                        String.join(" ", command.subList(0, Math.min(2, command.size())))
                                + " did not end within "
                                + limit.toSeconds()
                                + " s"
                                + before(output, withheld));
            }
            return output.get(READ_AFTER_EXIT, TimeUnit.SECONDS).ended(process.exitValue());
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new Failure(
                    Exit.TEMPORARY, "interrupted while running " + command.getFirst(), ex);
        } catch (final ExecutionException | TimeoutException ex) {
            // The exit code stands; only what it wrote could not be read.
            return new Tail(process.exitValue(), "", false, true);
        }
    }

    /** How long the output may still take once the program ended: a child may hold the pipe. */
    private static final long READ_AFTER_EXIT = 5;

    /** The end of a program's output, whether anything before it was cut, and how it ended. */
    private record Tail(int exit, String text, boolean cut, boolean unread) {

        static Tail of(final InputStream in, final int keep) throws IOException {
            if (keep == Integer.MAX_VALUE) {
                return of(new String(in.readAllBytes(), StandardCharsets.UTF_8), false);
            }
            byte[] kept = new byte[0];
            boolean cut = false;
            final byte[] chunk = new byte[8192];
            for (int read = in.read(chunk); read >= 0; read = in.read(chunk)) {
                final byte[] joined = Arrays.copyOf(kept, kept.length + read);
                System.arraycopy(chunk, 0, joined, kept.length, read);
                cut |= joined.length > keep;
                kept = Arrays.copyOfRange(joined, Math.max(0, joined.length - keep), joined.length);
            }
            return of(new String(kept, StandardCharsets.UTF_8), cut);
        }

        private static Tail of(final String text, final boolean cut) {
            // The first line of a cut tail is a piece, and a secret may be cut in it: a tail with
            // no
            // line end is that piece whole.
            final int end = text.indexOf('\n');
            return new Tail(-1, !cut ? text : end < 0 ? "" : text.substring(end + 1), cut, false);
        }

        Tail ended(final int code) {
            return new Tail(code, text, cut, unread);
        }

        Tail last() {
            final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            if (bytes.length <= TAIL_BYTES) {
                return this;
            }
            return of(
                            new String(
                                    Arrays.copyOfRange(
                                            bytes, bytes.length - TAIL_BYTES, bytes.length),
                                    StandardCharsets.UTF_8),
                            true)
                    .ended(exit);
        }

        String shown(final List<String> withheld) {
            return unread ? "its output could not be read" : said(text, cut, withheld);
        }
    }

    /**
     * The last lines of what a program wrote, each secret of {@code withheld} replaced and control
     * characters taken out, bounded, and the cut said.
     */
    static String said(final String text, final boolean cut, final List<String> withheld) {
        // Longest first, so a secret inside another leaves none of the longer one standing.
        final List<String> secrets =
                withheld.stream()
                        .filter(secret -> !secret.isBlank())
                        .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                        .toList();
        final List<String> lines =
                text.lines()
                        .map(LogRedactor::stripControls)
                        .map(line -> withheld(line, secrets))
                        .map(String::strip)
                        .filter(line -> !line.isEmpty())
                        .toList();
        final List<String> last =
                lines.subList(Math.max(0, lines.size() - TAIL_LINES), lines.size());
        String joined = String.join(" | ", last);
        final boolean shortened = cut || last.size() < lines.size() || joined.length() > TAIL_BYTES;
        joined = joined.substring(Math.max(0, joined.length() - TAIL_BYTES));
        return shortened ? "(earlier output cut) " + joined : joined;
    }

    /**
     * What a program run for the account's homeserver could repeat: {@code more}, the secrets laid
     * over the verb's environment and the homeserver's registration token.
     */
    static List<String> withheld(final Map<String, String> env, final Collection<String> more)
            throws Failure {
        final List<String> secrets = new ArrayList<>(more);
        env.forEach(
                (key, value) -> {
                    if (key.startsWith("PORELO_MATRIX_")
                            && (key.contains("TOKEN")
                                    || key.contains("PASSWORD")
                                    || key.contains("SECRET"))) {
                        secrets.add(value);
                    }
                });
        final Path token;
        try {
            token = HomeserverToken.file(env);
        } catch (final Failure ex) {
            // No place for a token can be named, so none was made there.
            return secrets;
        }
        if (Files.exists(token, LinkOption.NOFOLLOW_LINKS)) {
            secrets.add(HomeserverToken.registrationToken(env));
        }
        return secrets;
    }

    /** {@code line} with each secret replaced, or withheld whole when a piece of one stays. */
    private static String withheld(final String line, final List<String> secrets) {
        String clean = line;
        for (final String secret : secrets) {
            clean = clean.replace(secret, "<withheld>");
        }
        for (final String secret : secrets) {
            if (LogRedactor.containsSecretWindow(clean, secret)) {
                return "(a line withheld: it held a piece of a secret)";
            }
        }
        return clean;
    }

    /** What a run that was stopped wrote before, if it can still be read. */
    private static String before(final FutureTask<Tail> output, final List<String> withheld) {
        try {
            final String said = output.get(READ_AFTER_EXIT, TimeUnit.SECONDS).shown(withheld);
            return said.isEmpty() ? "" : "; it said: " + said;
        } catch (final ExecutionException | TimeoutException ex) {
            return "";
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "";
        }
    }

    private String program(final String name) throws Failure {
        if (name.contains("/")) {
            return name;
        }
        for (final String entry : environment.getOrDefault("PATH", "").split(":", -1)) {
            final Path folder = Path.of(entry);
            if (entry.isEmpty() || !folder.isAbsolute()) {
                continue;
            }
            final Path candidate = folder.resolve(name);
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        throw new Failure(Exit.CONFIG, name + " is not on the PATH the verb was given");
    }
}
