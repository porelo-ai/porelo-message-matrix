package org.fuin.porelo.message.matrix;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * {@code poll --into <inbound> [--persons | --direct] [--wait <seconds>]}: one sync, and every new
 * Porelo message in the account's rooms written into {@code inbound}; what it skipped is said on
 * stderr.
 */
final class Poll {

    private Poll() {}

    static void run(
            final List<String> args,
            final Config config,
            final Map<String, String> env,
            final PrintStream err)
            throws Failure {
        final PollService.Request request = request(args, Login.central(env));
        final List<String> skipped =
                new PollService(new MatrixClient(config), () -> StateDirectory.of(env))
                        .poll(request);
        if (!skipped.isEmpty()) {
            err.println(
                    "poll: skipped "
                            + skipped.size()
                            + " room message(s): "
                            + String.join("; ", skipped));
        }
    }

    /** The command line as a request, refused with 64 before the homeserver is asked. */
    static PollService.Request request(final List<String> args, final boolean central)
            throws Failure {
        // --persons: Porelo takes a person's words in the room too. --direct: run with a task's
        // token, only its direct chats with people. Without either they are skipped as before, so
        // a Porelo that does not know such files never finds one in its inbound.
        // --wait <seconds>: the homeserver holds the sync open until something arrives, so it is
        // handed over at once rather than at the next poll.
        final String usage =
                "usage: poll --into <inbound> [--persons | --direct] [--wait <seconds, at most "
                        + PollService.MAX_WAIT_SECONDS
                        + ">]";
        String mode = "";
        int wait = 0;
        if (args.size() < 2 || !"--into".equals(args.get(0))) {
            throw new Failure(Exit.USAGE, usage);
        }
        for (int i = 2; i < args.size(); i++) {
            final String arg = args.get(i);
            if (mode.isEmpty() && ("--persons".equals(arg) || "--direct".equals(arg))) {
                mode = arg;
            } else if (wait == 0
                    && "--wait".equals(arg)
                    && i + 1 < args.size()
                    && args.get(i + 1).matches("[1-9][0-9]?")
                    && Integer.parseInt(args.get(i + 1)) <= PollService.MAX_WAIT_SECONDS) {
                wait = Integer.parseInt(args.get(++i));
            } else {
                throw new Failure(Exit.USAGE, usage);
            }
        }
        final Path inbound = Path.of(args.get(1));
        if (!Files.isDirectory(inbound)) {
            throw new Failure(Exit.USAGE, "--into " + inbound + " is not a directory");
        }
        return new PollService.Request(
                inbound,
                switch (mode) {
                    case "--persons" -> PollService.Mode.PERSONS;
                    case "--direct" -> PollService.Mode.DIRECT;
                    default -> PollService.Mode.ROOM;
                },
                wait,
                central);
    }
}
