package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** Who is in a conversation's room, and taking a login's accounts out of it. */
final class RoomMembers {

    /** How often the room is read again while an account taken out is still in. */
    private static final int ROUNDS = 5;

    private RoomMembers() {}

    /** Every member of the room by id, with its membership. */
    static Map<String, String> members(final MatrixClient asMaker, final String room)
            throws Failure {
        final Map<String, String> members = new LinkedHashMap<>();
        for (final JsonNode event : asMaker.get(Ask.of(MatrixRoutes.MEMBERS, room)).path("chunk")) {
            members.put(
                    event.path("state_key").asText(""),
                    event.path("content").path("membership").asText(""));
        }
        return members;
    }

    /** Invited once; one found invited or joined after a lost answer is. */
    static void invite(final MatrixClient client, final String room, final String id)
            throws Failure {
        client.postOnce(
                Ask.of(MatrixRoutes.INVITE, room),
                MatrixClient.JSON.createObjectNode().put("user_id", id),
                () -> in(membership(client, room, id)) ? id : null);
    }

    /** Kicked once; one found out of the room after a lost answer is. */
    static void kick(
            final MatrixClient client,
            final String room,
            final String id,
            final @Nullable String reason)
            throws Failure {
        final ObjectNode body = MatrixClient.JSON.createObjectNode().put("user_id", id);
        if (reason != null) {
            body.put("reason", reason);
        }
        client.postOnce(
                Ask.of(MatrixRoutes.KICK, room),
                body,
                () -> in(membership(client, room, id)) ? null : id);
    }

    /** The membership of one account in a room, empty where it has none. */
    static String membership(final MatrixClient client, final String room, final String id)
            throws Failure {
        final JsonNode member =
                client.find(Ask.of(MatrixRoutes.STATE_OF, room, "m.room.member", id));
        return member == null ? "" : member.path("membership").asText("");
    }

    /** Whether a membership is in the room: joined, or invited. */
    static boolean in(final String membership) {
        return "join".equals(membership) || "invite".equals(membership);
    }

    /**
     * Kicks whoever {@code left} says of {@code read} is still in, reading the room again until
     * nobody is, so an account one of them invited meanwhile goes too; 75 after {@value #ROUNDS}
     * rounds.
     */
    static List<String> takeOut(
            final MatrixClient asMaker,
            final String room,
            final Map<String, String> read,
            final String alias,
            final String reason,
            final String who,
            final Function<Map<String, String>, List<String>> left)
            throws Failure {
        final List<String> removed = new ArrayList<>();
        List<String> still = left.apply(read);
        final int rounds = Limits.tries(ROUNDS);
        for (int round = 0; !still.isEmpty(); round++) {
            if (round == rounds) {
                throw new Failure(
                        Exit.TEMPORARY,
                        who
                                + " are still in "
                                + alias
                                + " after "
                                + rounds
                                + " rounds: "
                                + String.join(", ", still));
            }
            for (final String id : still) {
                try {
                    kick(asMaker, room, id, reason);
                    removed.add(id);
                } catch (final Failure failure) {
                    // One that left by itself meanwhile is refused a kick; the room read next says.
                    if (failure.exitCode() != Exit.NOT_PERMITTED) {
                        throw failure;
                    }
                }
            }
            still = left.apply(members(asMaker, room));
        }
        return removed;
    }

    /**
     * The dropped logins' own accounts, relays and tasks in the room, every provisioning account
     * first, so none invites its tasks back. A kept login's accounts are never touched.
     */
    static List<String> accounts(
            final Map<String, String> members,
            final Set<String> dropped,
            final Set<String> kept,
            final String server) {
        final Set<String> porelos = new LinkedHashSet<>();
        final Set<String> others = new LinkedHashSet<>();
        for (final String login : dropped) {
            final String own = porelo(login, server);
            if (kept.contains(login)) {
                continue;
            }
            for (final Map.Entry<String, String> member : members.entrySet()) {
                final String id = member.getKey();
                if (!in(member.getValue()) || !Login.owns(login, id, server)) {
                    continue;
                }
                if (id.equals(own)) {
                    porelos.add(id);
                } else {
                    others.add(id);
                }
            }
        }
        others.removeAll(porelos);
        final List<String> found = new ArrayList<>(porelos);
        found.addAll(others);
        return found;
    }

    private static String porelo(final String login, final String server) {
        return "@" + Administrator.ADMIN + "." + login + ":" + server;
    }
}
