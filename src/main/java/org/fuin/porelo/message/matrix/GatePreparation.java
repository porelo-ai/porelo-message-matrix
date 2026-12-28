package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The host's preparation of its homeserver's private gate, with the account's loopback port closed.
 * An administrator that already exists is never taken over: the gate keeps the token it was given.
 */
final class GatePreparation {
    private GatePreparation() {}

    static void run(final Map<String, String> env, final PrintStream out, final PrintStream err)
            throws Failure {
        try {
            final Path dir = GateFiles.directory(env);
            GateFiles.privateDirectory(dir);
            GateFiles.configure(env);
            GateFiles.privateDirectory(GateFiles.runtime(env));
            final boolean administrator;
            synchronized (GatePreparation.class) {
                try (var channel = GateFiles.lock(dir.resolve(".prepare.lock"));
                        var held = channel.lock()) {
                    administrator = administrator(env, err);
                }
            }
            final ObjectNode answer =
                    MatrixClient.JSON
                            .createObjectNode()
                            .put("gate", true)
                            .put("administrator", administrator);
            out.println(answer);
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "cannot prepare the gate's private files", ex);
        }
    }

    private static boolean administrator(final Map<String, String> env, final PrintStream err)
            throws IOException, Failure {
        final Path dir = GateFiles.directory(env);
        final Path socket = GateFiles.runtime(env).resolve("homeserver.sock");
        if (Files.notExists(socket, LinkOption.NOFOLLOW_LINKS)) {
            unchecked(err, "the homeserver has no socket yet");
            return false;
        }
        final MatrixClient nobody = new GateHomeserver(env).client("");
        try {
            final MatrixClient.Answer up = nobody.exchange(Ask.of(MatrixRoutes.VERSIONS), null);
            if (up.status() != 200) {
                unchecked(err, "the homeserver answered " + up.refusal());
                return false;
            }
        } catch (final Failure failure) {
            if (failure.exitCode() == Exit.TEMPORARY) {
                unchecked(err, failure.getMessage());
                return false;
            }
            throw failure;
        }
        final Path file = dir.resolve("admin-token");
        String kept = "";
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            final String token = GateFiles.readToken(file);
            final MatrixClient.Answer who =
                    nobody.as(token).exchange(Ask.of(MatrixRoutes.WHOAMI), null);
            if (who.status() == 200
                    && who.body().path("user_id").asText("").startsWith("@porelo:")) {
                verifyAdministrator(nobody.as(token));
                return true;
            }
            if (who.status() == 429 || who.status() >= 500) {
                throw Accounts.refused("asking whose administrator token the gate keeps", who);
            }
            kept = "; whoami with the token kept answered " + who.refusal();
        }
        if (!Accounts.available(nobody, "porelo")) {
            throw new Failure(
                    Exit.CONFIG,
                    "@porelo exists but the gate keeps no accepted administrator token; restore its original token to gate/admin-token with mode 0600 and run gate --prepare again; or, when the first gate --prepare was cut off and no token was ever kept, begin with an empty homeserver; an existing account is never taken over"
                            + kept);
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

    private static void unchecked(final PrintStream err, final @Nullable String why) {
        err.println(Main.NAME + ": gate: the administrator is not checked: " + why);
    }

    private static void verifyAdministrator(final MatrixClient client) throws Failure {
        final MatrixClient.Answer answer =
                client.exchange(
                        Ask.of(MatrixRoutes.USERNAME_AVAILABLE).with("username", "porelo"), null);
        if (answer.status() == 429 || answer.status() >= 500) {
            throw Accounts.refused("asking as the administrator", answer);
        }
        if (!List.of(200, 400).contains(answer.status())
                || answer.status() == 400 && !answer.errcode().equals("M_USER_IN_USE")) {
            throw new Failure(
                    Exit.CONFIG,
                    "@porelo is not the homeserver administrator; prepare a homeserver whose first registered account is @porelo; asking as administrator answered "
                            + answer.refusal());
        }
    }
}
