package org.fuin.porelo.message.matrix;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * A lifecycle verb's service called as its entry point maps to it: the options checked, the
 * settings read, and the answer written as the entry point prints it, with no stdin or stdout.
 */
final class LifecycleServices {

    private LifecycleServices() {}

    static String out(
            final String settings,
            final Map<String, String> env,
            final Unit unit,
            final String... args)
            throws Failure {
        final String verb = args[0];
        final List<String> rest = List.of(args).subList(1, args.length);
        final Held held = Held.from(env);
        final OwnHomeserver home =
                new OwnHomeserver(env, unit, new PrintStream(OutputStream.nullOutputStream()));
        if ("clear".equals(verb) && !rest.contains("--project")) {
            return written(new ClearService(held, home).whole());
        }
        final LifecycleRequest request = Lifecycle.request(verb, rest);
        final Settings read =
                Settings.read(new ByteArrayInputStream(settings.getBytes(StandardCharsets.UTF_8)))
                        .materialized(env);
        return written(
                switch (verb) {
                    case "setup" -> new SetupService(held, home).answer(request, read);
                    case "enroll" -> new EnrollService(held, home).answer(request, read);
                    case "retire" -> new RetireService(held, home).answer(request, read);
                    case "join" -> new JoinService(held, home).answer(request, read);
                    case "part" -> new PartService(held, home).answer(request, read);
                    case "clear" -> new ClearService(held, home).answer(request, read);
                    case "members" -> new MembersService(held, home).answer(request, read);
                    default -> throw new IllegalArgumentException(verb);
                });
    }

    private static String written(final com.fasterxml.jackson.databind.node.ObjectNode answer) {
        try {
            return MatrixClient.JSON.writeValueAsString(answer) + "\n";
        } catch (final com.fasterxml.jackson.core.JacksonException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
    }
}
