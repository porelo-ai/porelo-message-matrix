package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.time.Duration;
import org.fuin.porelo.forge.http.Route;
import org.jspecify.annotations.Nullable;

/** One request and its HTTP status and bytes, independent of how the homeserver is reached. */
interface Wire {

    /** With the wait the answer's {@code Retry-After} asks for, null where it asks for none. */
    record Reply(int statusCode, byte[] body, byte[] raw, @Nullable Duration retryAfter) {
        Reply(final int statusCode, final byte[] body) {
            this(statusCode, body, new byte[0], null);
        }
    }

    /** Sends the request, telling the observer {@code route} and nothing of its address. */
    Reply send(Route route, HttpRequest.Builder request) throws IOException, InterruptedException;
}
