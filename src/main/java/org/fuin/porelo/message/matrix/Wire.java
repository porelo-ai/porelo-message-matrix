package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.net.http.HttpRequest;
import org.fuin.porelo.forge.http.Route;

/** One request and its HTTP status and bytes, independent of how the homeserver is reached. */
interface Wire {

    record Reply(int statusCode, byte[] body, byte[] raw) {
        Reply(final int statusCode, final byte[] body) {
            this(statusCode, body, new byte[0]);
        }
    }

    /** Sends the request, telling the observer {@code route} and nothing of its address. */
    Reply send(Route route, HttpRequest.Builder request) throws IOException, InterruptedException;
}
