package org.fuin.porelo.message.matrix;

/** What {@code retire --conversation} answers. */
final class RetireService {

    /** Nothing to keep: the account is gone. */
    record Answer() implements Lifecycle.Answer {}

    private RetireService() {}
}
