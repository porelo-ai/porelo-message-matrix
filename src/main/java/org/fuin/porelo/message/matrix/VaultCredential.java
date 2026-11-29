package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The account's token for a room command, read from the person's vault through {@code porelo vault
 * credential} as git reads a credential: the helper runs with the caller's environment, its stderr
 * passes through bounded, and nothing it answers ever becomes a diagnostic.
 */
final class VaultCredential {

    private static final int CREDENTIAL_BYTES = 65_536;
    private static final Duration CREDENTIAL_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration READER_TIMEOUT = Duration.ofSeconds(1);

    private final Path porelo;

    /** The credential program is replaceable by a test's stand-in. */
    VaultCredential(final Path porelo) {
        this.porelo = porelo;
    }

    /** Reads one token over git's credential pipe, without retaining helper output in errors. */
    String token(
            final String entry,
            final int port,
            final Map<String, String> env,
            final PrintStream err)
            throws Failure {
        final ProcessBuilder builder =
                new ProcessBuilder(
                        porelo.toString(), "vault", "credential", "--entry", entry, "get");
        builder.environment().clear();
        builder.environment().putAll(env);
        try {
            return credential(builder.start(), entry, port, err);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw credentialFailure(entry);
        } catch (final IOException | ExecutionException | TimeoutException | Failure ex) {
            throw credentialFailure(entry);
        }
    }

    /**
     * Inherited pipes may outlive the helper, so neither readers nor cleanup may hold the caller.
     */
    private static String credential(
            final Process process, final String entry, final int port, final PrintStream err)
            throws IOException,
                    InterruptedException,
                    ExecutionException,
                    TimeoutException,
                    Failure {
        final long deadline = System.nanoTime() + Limits.services(CREDENTIAL_TIMEOUT).toNanos();
        final Set<ProcessHandle> descendants = new HashSet<>();
        final FutureTask<byte[]> output =
                new FutureTask<>(
                        () -> {
                            try (InputStream input = process.getInputStream()) {
                                return credentialAnswer(input);
                            }
                        });
        final FutureTask<Boolean> errors =
                new FutureTask<>(
                        () -> {
                            try (InputStream input = process.getErrorStream()) {
                                final byte[] buffer = new byte[4096];
                                int remaining = CREDENTIAL_BYTES;
                                int read;
                                while ((read = input.read(buffer)) >= 0) {
                                    if (Thread.currentThread().isInterrupted()) {
                                        return false;
                                    }
                                    final int shown = Math.min(read, remaining);
                                    err.write(buffer, 0, shown);
                                    remaining -= shown;
                                }
                                return true;
                            }
                        });
        Thread.ofPlatform().daemon().name("matrix-credential-stdout").start(output);
        Thread.ofPlatform().daemon().name("matrix-credential-stderr").start(errors);
        try {
            boolean requested = true;
            try (var input = process.getOutputStream()) {
                input.write(
                        ("protocol=http\nhost=127.0.0.1:" + port + "\n\n")
                                .getBytes(StandardCharsets.UTF_8));
            } catch (final IOException ex) {
                requested = false;
            }
            while (process.isAlive()) {
                descendants.addAll(process.descendants().toList());
                if (requested && output.isDone() && output.get().length > CREDENTIAL_BYTES) {
                    throw credentialFailure(entry);
                }
                final long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw credentialFailure(entry);
                }
                process.waitFor(
                        Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)),
                        TimeUnit.NANOSECONDS);
            }
            final long readDeadline =
                    Math.min(
                            deadline,
                            System.nanoTime() + Limits.services(READER_TIMEOUT).toNanos());
            // The answer first: it ends at its empty line, while stderr may stay open in a
            // descendant.
            final byte[] bytes =
                    requested && process.exitValue() == 0
                            ? output.get(
                                    Math.max(0, readDeadline - System.nanoTime()),
                                    TimeUnit.NANOSECONDS)
                            : new byte[0];
            try {
                errors.get(Math.max(0, readDeadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (final TimeoutException ex) {
                // A descendant may retain stderr after the helper has finished its answer.
            }
            if (!requested || process.exitValue() != 0) {
                throw credentialFailure(entry);
            }
            if (bytes.length > CREDENTIAL_BYTES) {
                throw credentialFailure(entry);
            }
            return password(SendService.utf8(bytes, "the credential answer"), entry);
        } finally {
            descendants.addAll(process.descendants().toList());
            descendants.forEach(ProcessHandle::destroyForcibly);
            // Process.destroyForcibly closes streams and can wait on a blocked reader.
            process.toHandle().destroyForcibly();
            output.cancel(true);
            errors.cancel(true);
        }
    }

    /** Git's empty line ends the answer even when an inherited pipe has no EOF. */
    private static byte[] credentialAnswer(final InputStream input) throws IOException {
        final byte[] bytes = new byte[CREDENTIAL_BYTES + 1];
        int length = 0;
        int start = 0;
        while (length < bytes.length) {
            final int value = input.read();
            if (value < 0) {
                break;
            }
            bytes[length++] = (byte) value;
            if (value == '\n') {
                if (length - start == 1 || (length - start == 2 && bytes[length - 2] == '\r')) {
                    break;
                }
                start = length;
            }
        }
        return Arrays.copyOf(bytes, length);
    }

    /** The helper's values never become a diagnostic, including for an invalid header token. */
    private static String password(final String answer, final String entry) throws Failure {
        String password = null;
        for (final String field : answer.split("\n", -1)) {
            final String line =
                    field.endsWith("\r") ? field.substring(0, field.length() - 1) : field;
            if (line.isEmpty()) {
                break;
            }
            final int equals = line.indexOf('=');
            if (equals < 1) {
                throw credentialFailure(entry);
            }
            if ("password".equals(line.substring(0, equals))) {
                if (password != null) {
                    throw credentialFailure(entry);
                }
                password = line.substring(equals + 1);
            }
        }
        if (password == null || !password.matches("[\\x21-\\x7e]+")) {
            throw credentialFailure(entry);
        }
        return password;
    }

    /** A fixed refusal with no helper output or exception cause. */
    private static Failure credentialFailure(final String entry) {
        return new Failure(Exit.CONFIG, "cannot read vault entry '" + entry + "'");
    }
}
