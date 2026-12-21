package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.NoSuchFileException;
import java.util.List;
import java.util.Map;

/**
 * {@code expel <login>}: deactivates a person's accounts and keeps their login taken on this host.
 * The command checks the login and the administrator's token and reaches the homeserver; what is
 * done there is {@link ExpelService}'s.
 */
final class Expel {

    /** In the homeserver's directory: one empty file per login expelled. */
    static final String DIRECTORY = "expelled-logins";

    private Expel() {}

    static void run(
            final List<String> args,
            final Map<String, String> env,
            final PrintStream out,
            final Unit unit,
            final PrintStream err)
            throws Failure {
        if (args.size() != 1) {
            throw new Failure(Exit.USAGE, "usage: expel <login>");
        }
        final String login = Login.name(args.getFirst());
        final String token = env.get(Config.ADMIN_TOKEN);
        if (token == null || token.isBlank()) {
            throw new Failure(
                    Exit.CONFIG,
                    "expel needs the homeserver administrator's token among the secrets on stdin");
        }
        final MatrixClient nobody = homeserver(env);
        final ExpelService.Answer answer =
                new ExpelService(
                                nobody,
                                Keep.retaking(nobody, env, unit, err),
                                HomeserverConf.directory(env))
                        .expel(new ExpelService.Request(login, token));
        out.println(json(answer));
    }

    /** The answer as the host's helper reads it. */
    static ObjectNode json(final ExpelService.Answer answer) {
        final ObjectNode json =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("login", answer.login())
                        .put("known", answer.known());
        final var expelled = json.putArray("expelled");
        answer.expelled().forEach(expelled::add);
        return json;
    }

    /**
     * The machine's homeserver, behind its gate: only its private socket reaches it, and only the
     * homeserver account that runs it expels.
     */
    private static MatrixClient homeserver(final Map<String, String> env) throws Failure {
        if (!gated(env)) {
            throw new Failure(
                    Exit.CONFIG,
                    "expel runs in the homeserver account, whose homeserver stands behind its gate"
                            + " (gate --prepare)");
        }
        return behindGate(env);
    }

    /** The homeserver the host keeps running, through its private socket alone. */
    static MatrixClient behindGate(final Map<String, String> env) throws Failure {
        try {
            return new GateHomeserver(env).client("");
        } catch (final NoSuchFileException ex) {
            throw new Failure(
                    Exit.TEMPORARY,
                    "the homeserver behind the gate is not running: " + ex.getMessage(),
                    ex);
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot reach the homeserver behind the gate: " + ex.getMessage(),
                    ex);
        }
    }

    /**
     * Whether the homeserver stands behind its gate; 78 where the gate is configured with the
     * account's loopback port open beside it, which reaches the homeserver past the gate.
     */
    static boolean gated(final Map<String, String> env) throws Failure {
        try {
            if (GateFiles.openPort(env)) {
                throw new Failure(Exit.CONFIG, OPEN_PORT);
            }
            return GateFiles.enabled(env);
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot read homeserver.conf: " + ex.getMessage(), ex);
        }
    }

    /** The refusal of a gate configured with the loopback port open. */
    static final String OPEN_PORT =
            "the homeserver's loopback port is configured open beside the gate, which reaches it past"
                    + " every rule of the gate: run gate --prepare to close it, and start the"
                    + " homeserver again";
}
