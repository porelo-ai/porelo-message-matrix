package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The host's preparation of its homeserver's private gate. An administrator that already exists is
 * never taken over, unless the homeserver that stood before the gate is adopted: then the gate gets
 * a session of its own, made by a run of this account's own homeserver.
 */
final class GatePreparation {
    private GatePreparation() {}

    /** With {@code adopted} the account's own homeserver where it stood before the gate. */
    static void run(
            final Map<String, String> env,
            final @Nullable Unit adopted,
            final PrintStream out,
            final PrintStream err)
            throws Failure {
        try {
            final Path dir = GateFiles.directory(env);
            GateFiles.privateDirectory(dir);
            GateFiles.configure(env, adopted != null);
            GateFiles.privateDirectory(GateFiles.runtime(env));
            final boolean administrator;
            synchronized (GatePreparation.class) {
                try (var channel = GateFiles.lock(dir.resolve(".prepare.lock"));
                        var held = channel.lock()) {
                    if (adopted != null) {
                        startAgain(env, adopted, err);
                    }
                    administrator = administrator(env, adopted, err);
                }
            }
            final ObjectNode answer =
                    MatrixClient.JSON
                            .createObjectNode()
                            .put("gate", true)
                            .put("administrator", administrator);
            if (GateFiles.adopted(env)) {
                answer.put("openPort", port(env));
                err.println(OPEN_PORT.formatted(port(env)));
            }
            out.println(answer);
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot prepare the gate's private files", ex);
        }
    }

    private static final String OPEN_PORT =
            "127.0.0.1:%d stays open beside the gate for the projects already there: every local"
                    + " account reaches the homeserver on it without the gate, which would refuse"
                    + " a login outside its group, an expelled one, a name that is not the"
                    + " caller's and a project's alias; so the gate admits this account alone";

    /** An adoption cut off between its stop and its start leaves the homeserver down. */
    private static void startAgain(
            final Map<String, String> env, final Unit unit, final PrintStream err)
            throws IOException, Failure {
        if (unit.installed() && !unit.active()) {
            unit.start();
            ReadinessProbe.awaitUp(URI.create("http://127.0.0.1:" + port(env)), env, unit, err);
        }
    }

    /** The loopback port the unit publishes: the file's, else the unit's own. */
    private static int port(final Map<String, String> env) throws IOException, Failure {
        final Path conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        return HomeserverConf.setting(conf, HomeserverConf.PORT) == null
                ? 8008
                : HomeserverConf.port(conf);
    }

    private static boolean administrator(
            final Map<String, String> env, final @Nullable Unit adopted, final PrintStream err)
            throws IOException, Failure {
        final Path dir = GateFiles.directory(env);
        final Path socket = GateFiles.runtime(env).resolve("homeserver.sock");
        if (Files.notExists(socket, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        final MatrixClient nobody = new GateHomeserver(env).client("");
        try {
            if (nobody.exchange("GET", "/_matrix/client/versions", null).status() != 200) {
                return false;
            }
        } catch (final Failure failure) {
            if (failure.exitCode() == Exit.TEMPORARY) {
                return false;
            }
            throw failure;
        }
        final Path file = dir.resolve("admin-token");
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            final String token = GateFiles.readToken(file);
            final MatrixClient.Answer who =
                    nobody.as(token).exchange("GET", "/_matrix/client/v3/account/whoami", null);
            if (who.status() == 200
                    && who.body().path("user_id").asText("").startsWith("@porelo:")) {
                verifyAdministrator(nobody.as(token));
                return true;
            }
        }
        if (!Accounts.available(nobody, "porelo")) {
            if (adopted != null) {
                adopt(env, adopted, file, err);
                return true;
            }
            throw new Failure(
                    Exit.CONFIG,
                    "@porelo exists but the gate keeps no accepted administrator token; restore its original token to gate/admin-token with mode 0600 and run gate --prepare again; an existing account is never taken over");
        }
        final Accounts.Session admin =
                Accounts.register(
                        nobody,
                        "porelo",
                        Accounts.secret(),
                        HomeserverToken.registrationToken(env));
        // Publish immediately: a later permission check failing must not lose the only token.
        GateFiles.write(file, admin.accessToken(), Files.exists(file, LinkOption.NOFOLLOW_LINKS));
        verifyAdministrator(nobody.as(admin.accessToken()));
        return true;
    }

    /**
     * A session of the gate's own for the {@code @porelo} that already exists, every other session
     * left as it is: Porelo keeps its token, never its password, so a new one locks nobody out.
     */
    private static void adopt(
            final Map<String, String> env, final Unit unit, final Path file, final PrintStream err)
            throws IOException, Failure {
        if (!unit.installed() || !unit.active()) {
            throw new Failure(
                    Exit.CONFIG,
                    "the homeserver on the gate's socket is not this account's running unit "
                            + LocalHomeserver.UNIT
                            + "; nothing was changed");
        }
        final String password =
                Keep.resetAdministrator(
                        URI.create("http://127.0.0.1:" + port(env)),
                        env,
                        unit,
                        Limits.machines(ReadinessProbe.START_TIMEOUT),
                        "homeserver",
                        err);
        // Signed in over the private socket, whose listener is checked, never over the port.
        final MatrixClient nobody = new GateHomeserver(env).client("");
        final Accounts.Session session = Accounts.login(nobody, Administrator.ADMIN, password);
        final MatrixClient admin = nobody.as(session.accessToken());
        try {
            verifyAdministrator(admin);
            GateFiles.write(
                    file, session.accessToken(), Files.exists(file, LinkOption.NOFOLLOW_LINKS));
        } catch (final IOException | Failure ex) {
            // Kept nowhere, so it must not stay valid; only this session is ended.
            admin.exchange(
                    "POST", "/_matrix/client/v3/logout", MatrixClient.JSON.createObjectNode());
            throw ex;
        }
    }

    private static void verifyAdministrator(final MatrixClient client) throws Failure {
        final MatrixClient.Answer answer =
                client.exchange(
                        "GET", "/_synapse/admin/v1/username_available?username=porelo", null);
        if (!List.of(200, 400).contains(answer.status())
                || answer.status() == 400 && !answer.errcode().equals("M_USER_IN_USE")) {
            throw new Failure(
                    Exit.CONFIG,
                    "@porelo is not the homeserver administrator; prepare a homeserver whose first registered account is @porelo");
        }
    }
}
