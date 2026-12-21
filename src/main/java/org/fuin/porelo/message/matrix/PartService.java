package org.fuin.porelo.message.matrix;

/** What {@code part --conversation} answers. */
final class PartService {

    /** What became of the person's membership. */
    sealed interface Answer extends Lifecycle.Answer {

        /** Not in the room: nothing to do. */
        record Absent() implements Answer {}

        /** Taken out of the conversation's room. */
        record Removed(String id) implements Answer {}
    }

    private PartService() {}
}
