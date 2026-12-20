package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintStream;
import java.util.List;
import java.util.stream.Stream;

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

    /** The delivery verbs Porelo may run, as functions of contract Transport 1. */
    private static final List<String> DELIVERY = List.of("send", "poll", "receipt", "read");

    /**
     * The lifecycle verbs Porelo may run, both the {@code lifecycle} member and functions, so the
     * two agree as the contract requires; {@code settings} lets a project file's draft be checked
     * before it is committed. The host and room commands are not among them.
     */
    private static final List<String> LIFECYCLE =
            Stream.concat(
                            Lifecycle.VERBS.stream().filter(verb -> !"close".equals(verb)),
                            Stream.of("settings"))
                    .toList();

    private Describe() {}

    static void run(final List<String> args, final PrintStream out) throws Failure {
        if (!args.isEmpty()) {
            throw new Failure(Exit.USAGE, "usage: describe");
        }
        final ObjectNode description =
                MatrixClient.JSON.createObjectNode().put("adapter", "matrix");
        final ObjectNode service =
                description
                        .putArray("services")
                        .addObject()
                        .put("name", "transport")
                        .put("contract", "Transport")
                        .put("version", 1);
        final var functions = service.putArray("functions");
        DELIVERY.forEach(functions::add);
        LIFECYCLE.forEach(functions::add);
        service.putArray("credentialKinds").add("token");
        description
                .put("waitsOn", "the room's homeserver")
                .put("poll", true)
                // receipt answers from the room's read receipts.
                .put("confirms", "read")
                .put("max_bytes", MAX_BYTES)
                // send takes --shown, the line a person reads in the room; the message
                // itself travels beside it.
                .put("shown", true)
                // poll takes --persons: a person's words in the room, handed over as their
                // own kind of file.
                .put("persons", true)
                // poll takes --direct, with a task's token: its direct chats with people;
                // send --to @user writes there.
                .put("direct", true)
                // poll takes --wait <seconds>: the homeserver holds the sync open until
                // something arrives.
                .put("waits", true)
                // send takes --mention @user:server: a pill and m.mentions in the room, so
                // that client highlights it.
                .put("mention", true)
                // enroll takes --display <nickname>, and rename --display <nickname>
                // changes it with the task's
                // own token: the name the room and the direct chat show for the task.
                .put("display", true)
                // setup to members take --conversation, a room of its own within the project, and
                // close ends one. Porelo refuses a transport naming a function its contract does
                // not know, so close is said by this alone.
                .put("conversations", true);
        // Porelo hands every secret on stdin, so none is in the environment, where /proc shows it
        // from the moment of exec; a Porelo that does not read this still hands them as below.
        description.put("secrets", "input");
        // One environment variable per credential, named per credential.
        final var credentials = description.putArray("credentials");
        credentials.addObject().put("name", Config.ACCESS_TOKEN).put("as", "env");
        // Lent from the person's vault for the verbs that register on a homeserver elsewhere.
        credentials
                .addObject()
                .put("name", Config.REGISTRATION_TOKEN)
                .put("as", "env")
                .putArray("lent")
                .add("setup")
                .add("enroll");
        // The homeserver the package installs, once it does; until then no host is claimed.
        description.putArray("hosts");
        // "sender" once Porelo defines the evidence that proves it; claimed without it, every
        // message is held.
        description.putArray("attests");
        // What Porelo runs to make a project's conversation: the homeserver, the room and the
        // accounts.
        final var lifecycle = description.putArray("lifecycle");
        LIFECYCLE.forEach(lifecycle::add);
        // --login scopes the accounts made on a central homeserver to one person.
        description.putArray("takes").add("login");
        // The host's client socket, which a person reaches over ssh; the host installs it here.
        description
                .putArray("sockets")
                .addObject()
                .put("role", "homeserver")
                .put("path", CLIENT_SOCKET);
        // How a host keeps the account's own homeserver: backup and restore with their directory.
        final ObjectNode keeps = description.putObject("keeps");
        keeps.putArray("backup").add("backup").add(KEPT_DIRECTORY);
        keeps.putArray("restore").add("restore").add(KEPT_DIRECTORY);
        try {
            out.println(MatrixClient.JSON.writeValueAsString(description));
        } catch (final JacksonException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
    }
}
