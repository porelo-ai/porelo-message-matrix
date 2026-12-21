package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A login's conversations on this machine's homeserver behind its gate: the login checked, and the
 * rooms it acts in.
 */
final class LoginRooms {

    private LoginRooms() {}

    /** Checks that {@code roomId} is invite-only and forbids guests, refusing with 78 otherwise. */
    static void checkRoom(
            final MatrixClient asLogin, final String configuredRoom, final String roomId)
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
                    "the login's account is not in the conversation's room "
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
            throw new Failure(
                    Exit.CONFIG,
                    configuredRoom
                            + " cannot be used as the conversation's room: "
                            + String.join("; ", wrong));
        }
    }

    /**
     * The login the verb acts for: {@code --login}, or the one Porelo kept from setup, which an
     * option must not contradict.
     */
    static String login(@Nullable final String login, final Held held) throws Failure {
        final String keptLogin = held.login();
        if (keptLogin != null && !keptLogin.isBlank()) {
            Login.name(keptLogin);
        }
        if (login != null
                && keptLogin != null
                && !keptLogin.isBlank()
                && !login.equals(keptLogin)) {
            throw new Failure(
                    Exit.CONFIG,
                    "--login "
                            + login
                            + " does not match "
                            + Config.LOGIN
                            + " ("
                            + keptLogin
                            + ") in the environment");
        }
        return Login.name(
                login != null
                        ? login
                        : held.required(
                                Config.LOGIN, "a conversation needs --login to name this person"));
    }

    /**
     * Who is joined or invited in another room {@code asMachine} is in than {@code room}, each with
     * that room's id.
     */
    static Map<String, String> membersElsewhere(final MatrixClient asMachine, final String room)
            throws Failure {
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

    /** A room's id, its alias resolved when an alias is given. */
    static String resolveRoom(final MatrixClient asMachine, final String configuredRoom)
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
                    "the room " + configuredRoom + " does not exist on the homeserver");
        }
        return found.path("room_id").asText("");
    }
}
