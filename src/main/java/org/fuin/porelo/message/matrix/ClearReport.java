package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;

/** What {@code clear} took away, and what it could not, each with why. */
final class ClearReport {

    private final ObjectNode answer = MatrixClient.JSON.createObjectNode();

    ClearReport() {
        answer.putArray("removed");
        answer.putArray("kept");
    }

    void removed(final String what) {
        answer.withArray("removed").add(what);
    }

    void kept(final String what, @Nullable final String why) {
        answer.withArray("kept").addObject().put("what", what).put("why", why == null ? "" : why);
    }

    ObjectNode answer() {
        return answer;
    }
}
