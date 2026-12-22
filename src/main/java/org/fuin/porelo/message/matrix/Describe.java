package org.fuin.porelo.message.matrix;

import java.io.PrintStream;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.messaging.common.Service;
import org.fuin.porelo.contracts.messaging.transport.Credential;
import org.fuin.porelo.contracts.messaging.transport.DescribeAnswer;
import org.fuin.porelo.contracts.messaging.transport.Keeps;
import org.fuin.porelo.contracts.messaging.transport.Socket;
import org.fuin.porelo.contracts.messaging.transport.TransportContract;

/**
 * {@code describe}: what the transport is, as one JSON object. It reads nothing - no configuration,
 * no network - and claims nothing it does not do: a fact claimed in {@code attests} whose evidence
 * is missing makes Porelo hold the message.
 */
final class Describe {

    /**
     * The largest message carried whatever its content. An event is 64 KiB in all, and JSON
     * escaping grows a message by up to six times (a control character becomes {@code \u0001});
     * measured against Tuwunel, the worst content fits 10,727 bytes and plain ASCII 64,397. So this
     * is a promise for every message, with room left for the envelope and a signature of up to 2
     * KiB.
     */
    static final int MAX_BYTES = 10_240;

    /** The client socket a host installs for its homeserver, owned by the homeserver's account. */
    static final String CLIENT_SOCKET = "/run/porelo-matrix/client.sock";

    /** The argument a caller of {@code keeps} replaces whole by the directory it keeps. */
    static final String KEPT_DIRECTORY = "<dir>";

    /** The delivery verbs Porelo may run, as functions of contract Transport. */
    private static final List<String> DELIVERY = List.of("send", "poll", "receipt", "read");

    /**
     * The lifecycle verbs Porelo may run, both the {@code lifecycle} member and functions, so the
     * two agree as the contract requires; {@code settings} lets a project file's draft be checked
     * before it is committed. The host and room commands are not among them.
     */
    private static final List<String> LIFECYCLE =
            Stream.concat(Lifecycle.VERBS.stream(), Stream.of("settings")).toList();

    private Describe() {}

    static void run(final List<String> args, final PrintStream out) throws Failure {
        if (!args.isEmpty()) {
            throw new Failure(Exit.USAGE, "usage: describe");
        }
        out.println(description().toJson());
    }

    private static DescribeAnswer description() {
        final Contract contract = TransportContract.CONTRACT;
        return DescribeAnswer.builder()
                .adapter("matrix")
                .services(
                        List.of(
                                new Service(
                                        contract.service(),
                                        contract.contract(),
                                        contract.version(),
                                        Stream.concat(DELIVERY.stream(), LIFECYCLE.stream())
                                                .toList(),
                                        List.of("token"))))
                .waitsOn("the room's homeserver")
                .poll(true)
                // receipt answers from the room's read receipts.
                .confirms("read")
                .max_bytes((long) MAX_BYTES)
                // send takes --shown, the line a person reads in the room; the message
                // itself travels beside it.
                .shown(true)
                // poll takes --persons: a person's words in the room, handed over as their
                // own kind of file.
                .persons(true)
                // poll takes --wait <seconds>: the homeserver holds the sync open until
                // something arrives.
                .waits(true)
                // send takes --mention @user:server: a pill and m.mentions in the room, so
                // that client highlights it.
                .mention(true)
                // enroll takes --display <nickname>, and rename --display <nickname>
                // changes it with the task's
                // own token: the name the room shows for the task.
                .display(true)
                // setup to members need --conversation, a room of its own within the project, and
                // close ends one.
                .conversations(true)
                // Porelo hands every secret on stdin, so none is in the environment, where /proc
                // shows it from the moment of exec; a Porelo that does not read this still hands
                // them as below.
                .secrets("input")
                // One environment variable per credential, named per credential.
                .credentials(List.of(new Credential(Config.ACCESS_TOKEN, "env", null)))
                // The homeserver the package installs, once it does; until then no host is claimed.
                .hosts(List.of())
                // "sender" once Porelo defines the evidence that proves it; claimed without it,
                // every message is held.
                .attests(List.of())
                // What Porelo runs to make a project's conversation on this machine's homeserver:
                // its room and its accounts.
                .lifecycle(LIFECYCLE)
                // --login: the person on this machine whose conversations the verb acts in.
                .takes(List.of("login"))
                // The host's client socket, which a person reaches over ssh; the host installs it
                // here.
                .sockets(List.of(new Socket("homeserver", CLIENT_SOCKET)))
                // How a host keeps the homeserver its homeserver account runs: backup and restore
                // with their directory.
                .keeps(
                        new Keeps(
                                List.of("backup", KEPT_DIRECTORY),
                                List.of("restore", KEPT_DIRECTORY)))
                .build();
    }
}
