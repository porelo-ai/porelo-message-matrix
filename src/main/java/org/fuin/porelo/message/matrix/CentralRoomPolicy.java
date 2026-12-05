package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.Provisioning.required;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Checks account names and room access on a central homeserver. */
final class CentralRoomPolicy {

    private CentralRoomPolicy() {}

    /**
     * Checks that {@code roomId} is invite-only and forbids guests; when {@code leaveWhenWrong} is
     * true, leaves the room before refusing with 78.
     */
    static void checkCentralRoom(
            final MatrixClient asLogin,
            final String configuredRoom,
            final String roomId,
            final boolean leaveWhenWrong)
            throws Failure {
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(roomId);
        final @Nullable JsonNode joinRules;
        final @Nullable JsonNode guestAccess;
        try {
            joinRules = asLogin.find(path + "/state/m.room.join_rules");
            guestAccess = asLogin.find(path + "/state/m.room.guest_access");
        } catch (final Failure failure) {
            if (failure.exitCode() != Exit.NOT_PERMITTED) {
                throw failure;
            }
            throw new Failure(
                    Exit.CONFIG,
                    "the login's account is not in the project's room "
                            + configuredRoom
                            + ": invite it and run setup again",
                    failure);
        }
        final String joinRule = joinRules == null ? "" : joinRules.path("join_rule").asText("");
        final List<String> wrong = new ArrayList<>();
        if (!"invite".equals(joinRule)) {
            wrong.add("its join rule is " + joinRule + ", not invite");
        }
        if (guestAccess == null
                || !"forbidden".equals(guestAccess.path("guest_access").asText(""))) {
            wrong.add("guests are not forbidden");
        }
        if (!wrong.isEmpty()) {
            if (leaveWhenWrong) {
                asLogin.post(path + "/leave", MatrixClient.JSON.createObjectNode());
            }
            throw new Failure(
                    Exit.CONFIG,
                    configuredRoom
                            + " cannot be used as the project's room: "
                            + String.join("; ", wrong));
        }
    }

    // --- enroll, retire, join, part
    // ----------------------------------------------------------------------------

    static String centralTask(final LifecycleRequest options) throws Failure {
        final String task = required(options.task(), "--task");
        // Provisioning and relay names are reserved for the transport.
        if (Administrator.ADMIN.equals(task)
                || task.startsWith("porelo-relay-")
                || task.startsWith(Administrator.ADMIN + ".")) {
            throw new Failure(
                    Exit.CONFIG, "'" + task + "' is a transport account name, not a task's");
        }
        return task;
    }

    static String centralLogin(
            final LifecycleRequest options, final Held held, final OwnHomeserver home)
            throws Failure {
        final String keptLogin = held.login();
        if (keptLogin != null && !keptLogin.isBlank()) {
            Login.name(keptLogin);
        }
        if (options.login() != null
                && keptLogin != null
                && !keptLogin.isBlank()
                && !options.login().equals(keptLogin)) {
            throw new Failure(
                    Exit.CONFIG,
                    "--login "
                            + options.login()
                            + " does not match "
                            + Config.LOGIN
                            + " ("
                            + keptLogin
                            + ") in the environment");
        }
        return Login.name(
                options.login() != null
                        ? options.login()
                        : required(
                                held,
                                Config.LOGIN,
                                "a central homeserver needs --login to name this person"));
    }

    static void refuseAnotherProjectsCentral(
            final MatrixClient asMachine,
            final String server,
            final String room,
            final String project,
            final String localpart)
            throws Failure {
        final String userId = "@" + localpart + ":" + server;
        final String other = membersElsewhereCentral(asMachine, room).get(userId);
        if (other != null) {
            throw new Failure(
                    Exit.CONFIG,
                    userId
                            + " is in another room ("
                            + other
                            + "), not only project "
                            + project
                            + "'s: two projects give one task name, and it is left as it is");
        }
    }

    /**
     * Who is joined or invited in another room {@code asMachine} is in than {@code room}, each with
     * that room's id.
     */
    static Map<String, String> membersElsewhereCentral(
            final MatrixClient asMachine, final String room) throws Failure {
        final Map<String, String> members = new HashMap<>();
        for (final JsonNode joined :
                asMachine.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            final String id = joined.asText("");
            if (id.isEmpty() || id.equals(room)) {
                continue;
            }
            final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(id);
            for (final JsonNode member : asMachine.get(path + "/members").path("chunk")) {
                final String membership = member.path("content").path("membership").asText("");
                if ("join".equals(membership) || "invite".equals(membership)) {
                    members.putIfAbsent(member.path("state_key").asText(""), id);
                }
            }
        }
        return members;
    }

    /** The central room's id, its alias resolved when one is configured. */
    static String resolveCentralRoom(final MatrixClient asMachine, final String configuredRoom)
            throws Failure {
        if (!configuredRoom.startsWith("#")) {
            return configuredRoom;
        }
        final JsonNode found =
                asMachine.find(
                        "/_matrix/client/v3/directory/room/"
                                + MatrixClient.segment(configuredRoom));
        if (found == null) {
            throw new Failure(
                    Exit.CONFIG,
                    "the project's room " + configuredRoom + " does not exist on the homeserver");
        }
        return found.path("room_id").asText("");
    }
}
