package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.List;
import org.fuin.porelo.contracts.messaging.transport.SettingsAnswer;

/**
 * {@code settings [--loopback-only]}: the draft on stdin checked by {@link SettingsService}, its
 * findings printed as {@code {"refused": [...], "warnings": [...]}}, with {@code instance}, and
 * {@code feature} for the machine's gate, beside them for a draft nothing refused. It reads no
 * environment.
 */
final class SettingsCheck {

    private SettingsCheck() {}

    static void run(final List<String> args, final InputStream in, final PrintStream out)
            throws Failure {
        final boolean loopbackOnly = args.equals(List.of("--loopback-only"));
        if (!args.isEmpty() && !loopbackOnly) {
            throw new Failure(
                    Exit.USAGE,
                    "usage: settings [--loopback-only] < <the project's settings as JSON>");
        }
        SettingsService.Request request;
        try {
            request = new SettingsService.Request(in.readAllBytes(), loopbackOnly);
        } catch (final IOException ex) {
            request =
                    new SettingsService.Request(
                            new byte[0], String.valueOf(ex.getMessage()), loopbackOnly);
        }
        final SettingsService.Answer found = new SettingsService().check(request);
        out.println(
                SettingsAnswer.builder()
                        .refused(found.refused())
                        .warnings(found.warnings())
                        .instance(found.instance())
                        .feature(found.feature())
                        .build()
                        .toJson());
    }
}
