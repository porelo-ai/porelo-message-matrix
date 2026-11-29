package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** A person's conversation in one local room, with its login held only in the vault. */
final class Room {

    private final VaultCredential vault;

    /** The credential program is replaceable by a test's stand-in. */
    Room(final Path porelo) {
        this.vault = new VaultCredential(porelo);
    }

    /**
     * The {@code porelo} the caller's search path finds first, so an account's own install shadows
     * the machine's as it does for every other command; it runs with the caller's own rights.
     */
    static Path porelo(final Map<String, String> env) throws Failure {
        for (final String entry : env.getOrDefault("PATH", "").split(":")) {
            if (!entry.startsWith("/")) {
                continue;
            }
            final Path candidate = Path.of(entry, "porelo");
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate;
            }
        }
        throw new Failure(Exit.CONFIG, "no porelo on the search path to read the vault entry with");
    }

    /**
     * Runs a room verb as the caller asked it, its arguments checked before the helper is found.
     */
    static void start(
            final List<String> args,
            final Map<String, String> env,
            final PrintStream out,
            final PrintStream err)
            throws Failure {
        options(args);
        new Room(porelo(env)).run(args, env, out, err);
    }

    /** The checked command, before any helper or homeserver is called. */
    private record Options(
            String verb, String entry, String room, @Nullable Path file, boolean all) {}

    /** Reads, posts or waits in the named room. */
    void run(
            final List<String> args,
            final Map<String, String> env,
            final PrintStream out,
            final PrintStream err)
            throws Failure {
        final Options options = options(args);
        for (final String variable :
                List.of(
                        Config.ACCESS_TOKEN,
                        Config.ADMIN_TOKEN,
                        Config.REGISTRATION_TOKEN,
                        Config.MACHINE_SECRET)) {
            if (env.containsKey(variable)) {
                throw new Failure(
                        Exit.CONFIG, variable + " must be unset for room; use the vault entry");
            }
        }
        final int port = port(env);
        new RoomService(
                        (entry, at) -> vault.token(entry, at, env, err),
                        () -> StateDirectory.of(env))
                .run(
                        new RoomService.Request(
                                RoomService.Verb.valueOf(
                                        options.verb().toUpperCase(java.util.Locale.ROOT)),
                                options.entry(),
                                options.room(),
                                options.file(),
                                options.all(),
                                port),
                        new RoomService.Lines() {
                            @Override
                            public void line(final String line) {
                                out.println(line);
                            }

                            @Override
                            public boolean failed() {
                                return out.checkError();
                            }
                        });
    }

    /** Reads only an existing local configuration; a room command never chooses a new port. */
    private static int port(final Map<String, String> env) throws Failure {
        try {
            final String value =
                    LocalHomeserver.setting(
                            LocalHomeserver.directory(env).resolve("homeserver.conf"),
                            LocalHomeserver.PORT);
            if (value != null && value.matches("[0-9]{1,5}")) {
                final int port = Integer.parseInt(value);
                if (port > 0 && port <= 65_535) {
                    return port;
                }
            }
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot read the local homeserver's port");
        }
        throw new Failure(Exit.CONFIG, "the local homeserver's configuration must name a port");
    }

    /** Rejects ambiguous command shapes before any credential can be read. */
    private static Options options(final List<String> args) throws Failure {
        if (args.isEmpty() || !List.of("read", "post", "wait").contains(args.getFirst())) {
            throw usage();
        }
        final String verb = args.getFirst();
        String entry = null;
        String room = null;
        Path file = null;
        boolean all = false;
        for (int i = 1; i < args.size(); i++) {
            final String arg = args.get(i);
            if ("--all".equals(arg) && "read".equals(verb) && !all) {
                all = true;
            } else if ("--entry".equals(arg) && entry == null && i + 1 < args.size()) {
                entry = args.get(++i);
            } else if ("--room".equals(arg) && room == null && i + 1 < args.size()) {
                room = args.get(++i);
            } else if ("post".equals(verb) && file == null && !arg.startsWith("--")) {
                try {
                    file = Path.of(arg);
                } catch (final InvalidPathException ex) {
                    throw usage();
                }
            } else {
                throw usage();
            }
        }
        if (entry == null
                || entry.isBlank()
                || entry.startsWith("-")
                || entry.codePoints().anyMatch(Character::isISOControl)
                || room == null
                || !room.matches("![^\\s\\p{Cntrl}]+")
                || room.getBytes(StandardCharsets.UTF_8).length > 255
                || ("post".equals(verb) && file == null)) {
            throw usage();
        }
        return new Options(verb, entry, room, file, all);
    }

    /** The room group's calling shape. */
    private static Failure usage() {
        return new Failure(
                Exit.USAGE,
                "usage: room read [--all] | post <file> | wait --entry <vault entry> --room <room id>");
    }
}
