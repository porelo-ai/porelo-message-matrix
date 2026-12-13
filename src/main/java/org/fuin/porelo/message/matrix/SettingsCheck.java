package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.List;

/**
 * {@code settings [--loopback-only]}: the draft on stdin checked by {@link SettingsService}, its
 * findings printed as {@code {"refused": [...], "warnings": [...]}}, with {@code lent} and {@code
 * person} beside them for a draft nothing refused. It reads no environment.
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
        final ObjectNode answer = MatrixClient.JSON.createObjectNode();
        found.refused().forEach(answer.putArray("refused")::add);
        found.warnings().forEach(answer.putArray("warnings")::add);
        if (found.lent() != null) {
            answer.putObject("lent").put(Config.REGISTRATION_TOKEN, found.lent());
        }
        if (found.person() != null) {
            answer.put("person", found.person());
        }
        if (found.instance() != null) {
            answer.put("instance", found.instance());
        }
        if (found.feature() != null) {
            answer.put("feature", found.feature());
        }
        try {
            out.println(MatrixClient.JSON.writeValueAsString(answer));
        } catch (final JacksonException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
    }
}
