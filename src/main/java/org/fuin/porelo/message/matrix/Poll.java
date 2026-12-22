package org.fuin.porelo.message.matrix;

import java.io.PrintStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * {@code poll --into <inbound> [--persons] [--wait <seconds>]}: one sync, and every new Porelo
 * message in the account's rooms written into {@code inbound}; what it skipped is said on stderr.
 */
final class Poll {

    private Poll() {}

    static void run(
            final List<String> args,
            final Config config,
            final Map<String, String> env,
            final PrintStream err)
            throws Failure {
        final boolean ofALogin = Login.ofALogin(env);
        if (!ofALogin && Settings.hosted(config.homeserver())) {
            // Behind the gate only a person's own account is a person, and the login says whose.
            throw new Failure(
                    Exit.CONFIG,
                    "the homeserver is this machine's, behind its gate, and "
                            + Config.LOGIN
                            + " names no login");
        }
        final PollService.Request request = request(args, ofALogin);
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
    static PollService.Request request(final List<String> args, final boolean ofALogin)
            throws Failure {
        // --persons: Porelo takes a person's words in the room too. Without it they are skipped,
        // so a Porelo that does not know such files never finds one in its inbound.
        // --wait <seconds>: the homeserver holds the sync open until something arrives, so it is
        // handed over at once rather than at the next poll.
        final String usage = "usage: poll --into <inbound> [--persons] [--wait <seconds>]";
        boolean persons = false;
        int wait = 0;
        if (args.size() < 2 || !"--into".equals(args.get(0))) {
            throw new Failure(Exit.USAGE, usage);
        }
        for (int i = 2; i < args.size(); i++) {
            final String arg = args.get(i);
            if (!persons && "--persons".equals(arg)) {
                persons = true;
            } else if (wait == 0
                    && "--wait".equals(arg)
                    && i + 1 < args.size()
                    && args.get(i + 1).matches("[1-9][0-9]*")) {
                wait = held(args.get(++i));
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
                persons ? PollService.Mode.PERSONS : PollService.Mode.ROOM,
                wait,
                ofALogin);
    }

    /**
     * How long the homeserver holds the sync for a wait of {@code seconds}: never past what each
     * limit that outlasts a held sync is set for.
     */
    private static int held(final String seconds) {
        return new BigInteger(seconds)
                .min(BigInteger.valueOf(PollService.MAX_WAIT_SECONDS))
                .intValueExact();
    }
}
