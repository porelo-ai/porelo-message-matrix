package org.fuin.porelo.message.matrix;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.fuin.porelo.forge.http.Route;

/** A test's own request, given as the path and query a homeserver reads. */
final class RawAsk {

    private RawAsk() {}

    static Ask get(final String address) {
        return of("GET", address);
    }

    static Ask put(final String address) {
        return of("PUT", address);
    }

    static Ask post(final String address) {
        return of("POST", address);
    }

    static Ask of(final String method, final String address) {
        final String[] parts = address.split("\\?", 2);
        Ask ask = Ask.of(new Route("matrix", method, parts[0]));
        if (parts.length == 2) {
            for (final String pair : parts[1].split("&")) {
                final String[] value = pair.split("=", 2);
                ask = ask.with(value[0], URLDecoder.decode(value[1], StandardCharsets.UTF_8));
            }
        }
        return ask;
    }
}
