package org.fuin.porelo.message.matrix;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The account's user session, as the verb was given it: {@code systemctl --user} and podman reach
 * the account's own homeserver through it, so they start from the verb's environment alone, never
 * the one this process inherited. A verb given no session reaches no unit, which keeps a test that
 * runs a verb from stopping the machine's own homeserver.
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
                    "the account's own homeserver needs the account's user session:"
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
