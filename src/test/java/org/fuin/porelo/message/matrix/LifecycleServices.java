package org.fuin.porelo.message.matrix;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * A lifecycle verb's service called as its entry point maps to it: the options checked, the
 * settings read, and the answer written as the entry point prints it, with no stdin or stdout.
 */
final class LifecycleServices {

    private LifecycleServices() {}

    static String out(final String settings, final Map<String, String> env, final String... args)
            throws Failure {
        final String verb = args[0];
        final List<String> rest = List.of(args).subList(1, args.length);
        final Lifecycle.Request request = LifecycleOptions.request(verb, rest);
        final Settings read =
                Settings.read(new ByteArrayInputStream(settings.getBytes(StandardCharsets.UTF_8)));
        return written(
                Lifecycle.answer(request, read, Held.from(env), () -> StateDirectory.of(env)));
    }

    private static String written(final Lifecycle.Answer answer) {
        return Lifecycle.written(answer) + "\n";
    }
}
