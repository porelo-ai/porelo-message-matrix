package org.fuin.porelo.message.matrix;

import java.util.List;

/**
 * {@code rename --display <nickname>}, run with a task's own token: the name its account shows in
 * the room and in its direct chats - the task's label, changed.
 */
final class Rename {

    private Rename() {}

    static void run(final List<String> args, final Config config) throws Failure {
        if (args.size() != 2 || !"--display".equals(args.get(0))) {
            throw new Failure(Exit.USAGE, "usage: rename --display <nickname>");
        }
        final String nickname = LifecycleOptions.display(args.get(1));
        new RenameService(new MatrixClient(config)).rename(nickname);
    }
}
