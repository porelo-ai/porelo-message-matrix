package org.fuin.porelo.message.matrix;

import java.util.SequencedMap;

/** What {@code enroll --conversation} answers, and the rule a task's name keeps. */
final class EnrollService {

    /**
     * What Porelo keeps of a task's account: its secrets, its address, and whether {@code retire}
     * must take it back when the task stops. The secrets hold its token, so they are never shown.
     */
    record Answer(SequencedMap<String, String> secrets, String address, boolean leaves)
            implements Lifecycle.Answer {
        @Override
        public String toString() {
            return "Answer[address=" + address + ", leaves=" + leaves + "]";
        }
    }

    private EnrollService() {}

    /**
     * Refuses a task name {@code members} would not read back as a task of the project, before
     * anything is made: such a task would get no line meant for it.
     */
    static void refuseANameNoTask(final String project, final String task) throws Failure {
        if (!Members.task(task, project)) {
            if (("porelo-" + project + "-").startsWith("porelo-relay-")) {
                throw new Failure(
                        Exit.CONFIG,
                        "project "
                                + project
                                + " can enroll no task: porelo-relay-… names only a project's relay");
            }
            throw new Failure(
                    Exit.CONFIG,
                    "'"
                            + task
                            + "' is not a task name of project "
                            + project
                            + ": a task is enrolled as porelo-"
                            + project
                            + "-<task>, not ending in a dot");
        }
    }
}
