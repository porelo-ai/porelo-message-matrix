package org.fuin.porelo.message.matrix;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** What {@code clear} took away, and what it could not, each with why. */
final class ClearReport {

    /** Something left in place, and why; an empty why when none was given. */
    record Kept(String what, String why) {}

    private final List<String> removed = new ArrayList<>();

    private final List<Kept> kept = new ArrayList<>();

    void removed(final String what) {
        removed.add(what);
    }

    void kept(final String what, @Nullable final String why) {
        kept.add(new Kept(what, why == null ? "" : why));
    }

    /** What was said so far, in the order it was said. */
    ClearService.Answer answer() {
        return new ClearService.Answer(List.copyOf(removed), List.copyOf(kept));
    }
}
