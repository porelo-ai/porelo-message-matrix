package org.fuin.porelo.message.matrix;

import org.jspecify.annotations.Nullable;

/** A lifecycle verb's options, checked: the project, and whom and how it acts on. */
record LifecycleRequest(
        String project,
        @Nullable String task,
        @Nullable String person,
        boolean reset,
        boolean token,
        boolean loopbackOnly,
        @Nullable String display,
        @Nullable String login) {}
