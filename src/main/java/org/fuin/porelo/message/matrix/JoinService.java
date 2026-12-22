package org.fuin.porelo.message.matrix;

import java.net.URI;

/** What {@code join --conversation} answers: where the person signs in, and to which room. */
final class JoinService {

    /** Where a person signs in: the homeserver, and its port when it is this machine's loopback. */
    record Where(String homeserver, boolean loopback, int port) {

        /** The port a homeserver's plain HTTP address means when it names none. */
        private static final int HTTP_PORT = 80;

        static Where of(final URI url) {
            final int port = url.getPort();
            return new Where(
                    url.toString(), Lifecycle.loopback(url), port == -1 ? HTTP_PORT : port);
        }
    }

    /** What Porelo keeps of a person's {@code join}. */
    sealed interface Answer extends Lifecycle.Answer {

        /** A person invited into the conversation's room, who signs in with their own login. */
        record Invited(Where where, String user, String room, String shown) implements Answer {}
    }

    private JoinService() {}
}
