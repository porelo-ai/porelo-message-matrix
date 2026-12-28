package org.fuin.porelo.message.matrix;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.fuin.porelo.forge.http.Route;

/**
 * One request's route, with what belongs to this request alone kept apart from it: the arguments of
 * its path and its query.
 */
final class Ask {

    private final Route route;

    private final List<String> arguments;

    private final String query;

    private final boolean held;

    private Ask(
            final Route route,
            final List<String> arguments,
            final String query,
            final boolean held) {
        this.held = held;
        this.route = route;
        this.arguments = arguments;
        this.query = query;
    }

    /** With the path's arguments in the template's order, each as it is and not yet encoded. */
    static Ask of(final Route route, final String... arguments) {
        return new Ask(route, List.of(arguments), "", false);
    }

    /** This request with one more value in its query, not yet encoded. */
    Ask with(final String name, final String value) {
        return new Ask(
                route,
                arguments,
                query + (query.isEmpty() ? "?" : "&") + name + "=" + segment(value),
                held);
    }

    Route route() {
        return route;
    }

    /**
     * Whether asking it a second time is as good as once: a read or a write that changes nothing
     * more, unless the homeserver is to hold its answer back, whose caller asks again by itself.
     */
    boolean repeatable() {
        return MatrixRoutes.repeatable(route) && !held;
    }

    /** This sync, its answer held back by the homeserver for up to {@code millis}. */
    Ask heldFor(final long millis) {
        final Ask asked = with("timeout", String.valueOf(millis));
        return new Ask(route, arguments, asked.query, millis > 0);
    }

    /**
     * The path and the query, encoded.
     *
     * @throws Refused for an argument that names nothing: a blank one or a dot segment
     */
    String address() throws Refused {
        try {
            return route.path(arguments.stream().map(Ask::segment).toArray(String[]::new)) + query;
        } catch (final IllegalArgumentException ex) {
            // The route's words name its template, never the argument.
            throw new Refused(String.valueOf(ex.getMessage()), ex);
        }
    }

    static String segment(final String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** The route alone: an argument or a query may be a secret or another person's. */
    @Override
    public String toString() {
        return route.method() + " " + route.template();
    }

    /** An argument no address can hold, so nothing was sent. */
    static final class Refused extends Failure {

        private static final long serialVersionUID = 1L;

        Refused(final String reason, final Throwable cause) {
            super(Exit.PROTOCOL, reason, cause);
        }
    }
}
