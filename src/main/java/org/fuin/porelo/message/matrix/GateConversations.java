package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The room of a project's conversation, made and ended by the host's gate as the homeserver's
 * administrator for the one login it knows from the socket. Nobody is let in by a name a request
 * carries, and a room that stands opens again only to a login already in it.
 */
final class GateConversations {

    /** The login that made a conversation: it also takes others out and ends it. */
    private static final int MAKER = 60;

    /** Any login in it, its Porelo alone: it lets others in. */
    private static final int GUEST = 50;

    /** What only the administrator reaches, as the room's creator. */
    private static final int NOBODY = 100;

    private static final String REASON = "The conversation ended";

    /** The homeserver's holder, so no room stands while nothing holds its feature. */
    @FunctionalInterface
    interface Holder {

        /** Has it hold until it counts no room; fails when it does not. */
        void hold() throws Failure;
    }

    /** What became of a request, the room where there is one, and why a foreign one is refused. */
    record Outcome(State state, String room, String why) {

        Outcome(final State state, final String room) {
            this(state, room, "");
        }

        private static Outcome foreign(final ProjectRoom.Foreign foreign) {
            return new Outcome(State.FOREIGN, "", String.valueOf(foreign.getMessage()));
        }
    }

    /** {@code REFUSED} says no more than that: whose conversation it is stays unsaid. */
    enum State {
        OPEN,
        CLOSED,
        REFUSED,
        /** Somebody else's room stands under the alias; why names its maker. */
        FOREIGN,
        TASKS_LEFT,
        MISSING
    }

    private final MatrixClient admin;
    private final String adminId;
    private final String server;
    private final String login;

    GateConversations(final MatrixClient admin, final String adminId, final String login) {
        this.admin = admin;
        this.adminId = adminId;
        this.server = AdminRoom.server(adminId);
        this.login = login;
    }

    /** The room made, or opened again for a login in it; a closed one stays closed. */
    Outcome open(final Conversation conversation, final Holder holder) throws Failure {
        final String alias = conversation.alias(server);
        final JsonNode found = find(alias);
        if (found == null) {
            holder.hold();
            final Outcome made = make(conversation, holder);
            // A count before the room stood may have let go, so it holds again.
            holder.hold();
            return made;
        }
        return reopen(alias, found, holder);
    }

    /** The room that stands under the alias, opened only for a login in it. */
    private Outcome reopen(final String alias, final JsonNode found, final Holder holder)
            throws Failure {
        final String room;
        try {
            room = ProjectRoom.ours(admin, adminId, alias, Place.roomId(found, alias));
        } catch (final ProjectRoom.Foreign foreign) {
            return Outcome.foreign(foreign);
        }

        final Map<String, String> members = RoomMembers.members(admin, room);
        final String person = person();
        final String porelo = porelo();
        if (!in(members, person) && !in(members, porelo)
                || banned(members, person)
                || banned(members, porelo)) {
            return new Outcome(State.REFUSED, "");
        }
        if (admin.find(Ask.of(MatrixRoutes.STATE, room, Conversation.CLOSED)) != null) {
            return new Outcome(State.CLOSED, room);
        }
        // A room whose making was cut short may not be held yet.
        holder.hold();
        boolean invited = false;
        for (final String id : List.of(porelo, person)) {
            if (!in(members, id)) {
                RoomMembers.invite(admin, room, id);
                invited = true;
            }
        }
        if (invited && !stillIn(room, in(members, porelo) ? porelo : person)) {
            return new Outcome(State.REFUSED, "");
        }
        letInviteItsOwn(room);
        return new Outcome(State.OPEN, room);
    }

    /**
     * Ended for good: nobody speaks, invites or changes anything any more, whoever is in stays and
     * reads, and the relays' accounts go. Only for the login that made it, and not while a task is
     * in. Run again, it finishes what is left and changes nothing else.
     */
    Outcome close(final Conversation conversation) throws Failure {
        final String alias = conversation.alias(server);
        final JsonNode found = find(alias);
        if (found == null) {
            return new Outcome(State.MISSING, "");
        }
        final String room;
        try {
            room = ProjectRoom.ours(admin, adminId, alias, Place.roomId(found, alias));
        } catch (final ProjectRoom.Foreign foreign) {
            return Outcome.foreign(foreign);
        }

        final JsonNode power = admin.get(Ask.of(MatrixRoutes.STATE, room, "m.room.power_levels"));
        if (power.path("users").path(porelo()).asInt(0) < MAKER) {
            return new Outcome(State.REFUSED, "");
        }
        final Map<String, String> members = RoomMembers.members(admin, room);
        // A run cut short after its mark is finished, though a task slipped in meanwhile.
        final boolean marked =
                admin.find(Ask.of(MatrixRoutes.STATE, room, Conversation.CLOSED)) != null;
        if (!marked && holdsATask(members, conversation.project())) {
            return new Outcome(State.TASKS_LEFT, room);
        }
        // Silent first: a run cut short leaves no room marked ended that is still written to.
        final ObjectNode silent = silent(power);
        if (!silent.equals(power)) {
            admin.put(Ask.of(MatrixRoutes.SET_STATE, room, "m.room.power_levels"), silent);
        }
        if (!marked) {
            admin.put(
                    Ask.of(MatrixRoutes.SET_STATE, room, Conversation.CLOSED),
                    MatrixClient.JSON.createObjectNode());
        }
        // One already out too: a run cut short before its account went is finished here.
        for (final String relay : relays(conversation, members)) {
            if (in(members, relay)) {
                RoomMembers.kick(admin, room, relay, REASON);
            }
            admin.put(
                    Ask.of(MatrixRoutes.SET_USER, relay),
                    MatrixClient.JSON.createObjectNode().put("deactivated", true));
        }
        return new Outcome(State.CLOSED, room);
    }

    /**
     * Whether the account that let this login in is still there. One taken out meanwhile opens
     * nothing: what was invited for it goes again.
     */
    private boolean stillIn(final String room, final String entitled) throws Failure {
        final Map<String, String> now = RoomMembers.members(admin, room);
        if (in(now, entitled)) {
            return true;
        }
        for (final String id : List.of(porelo(), person())) {
            if (in(now, id)) {
                RoomMembers.kick(admin, room, id, null);
            }
        }
        return false;
    }

    /**
     * Gives this login's Porelo the power to invite, which its own relay and tasks come in by; one
     * let in by another login has none yet.
     */
    private void letInviteItsOwn(final String room) throws Failure {
        final ObjectNode power =
                admin.get(Ask.of(MatrixRoutes.STATE, room, "m.room.power_levels")).deepCopy();
        if (power.path("users").path(porelo()).asInt(0) < GUEST) {
            power.withObjectProperty("users").put(porelo(), GUEST);
            admin.put(Ask.of(MatrixRoutes.SET_STATE, room, "m.room.power_levels"), power);
        }
    }

    private Outcome make(final Conversation conversation, final Holder holder) throws Failure {
        // One request, so no room ever stands that its maker is not in.
        final ObjectNode request =
                MatrixClient.JSON
                        .createObjectNode()
                        // The creator's power has no bound from this version on, so closing takes
                        // it from nobody.
                        .put("room_version", "12")
                        .put("preset", "private_chat")
                        .put("visibility", "private")
                        .put("room_alias_name", conversation.aliasLocalpart())
                        .put(
                                "name",
                                "Porelo: " + conversation.project() + ", " + conversation.name());
        request.putArray("invite").add(porelo()).add(person());
        final ObjectNode power =
                request.putObject("power_level_content_override")
                        .put("state_default", NOBODY)
                        // A login's Porelo lets others in, never a task, which would let an agent.
                        .put("invite", GUEST)
                        // Its maker alone takes others out, and nobody takes away what was said.
                        .put("kick", MAKER)
                        .put("ban", MAKER)
                        .put("redact", NOBODY);
        power.putObject("users").put(porelo(), MAKER);
        request.putArray("initial_state")
                .addObject()
                .put("type", "m.room.guest_access")
                .put("state_key", "")
                .putObject("content")
                .put("guest_access", "forbidden");
        final String alias = conversation.alias(server);
        return admin.makeOnce(
                Ask.of(MatrixRoutes.CREATE_ROOM),
                request,
                made -> new Outcome(State.OPEN, Place.roomId(made, alias)),
                () -> {
                    final JsonNode found = find(alias);
                    // Another login may have made it meanwhile, so it is no more than one found.
                    return found == null ? null : reopen(alias, found, holder);
                });
    }

    /** The room's levels with every act out of everybody's reach; who made it stays readable. */
    private static ObjectNode silent(final JsonNode power) {
        final ObjectNode silent = MatrixClient.JSON.createObjectNode();
        silent.set("users", power.path("users").deepCopy());
        silent.put("users_default", 0);
        for (final String act :
                List.of("events_default", "state_default", "invite", "kick", "ban", "redact")) {
            silent.put(act, NOBODY);
        }
        silent.putObject("events").put("m.room.redaction", NOBODY);
        silent.putObject("notifications").put("room", NOBODY);
        return silent;
    }

    /** Each login's relay that is or was in the room. */
    private List<String> relays(
            final Conversation conversation, final Map<String, String> members) {
        return members.keySet().stream()
                .filter(id -> id.startsWith("@" + conversation.relayPrefix()))
                .filter(id -> Login.owner(id, server) != null)
                .toList();
    }

    private boolean holdsATask(final Map<String, String> members, final String project) {
        return members.entrySet().stream()
                .anyMatch(
                        member ->
                                RoomMembers.in(member.getValue())
                                        && task(member.getKey(), project));
    }

    /** Any login's task of the project. */
    private boolean task(final String id, final String project) {
        final String owner = Login.owner(id, server);
        if (owner == null) {
            return false;
        }
        final String local = GateRules.localpart(id);
        return local.length() > owner.length()
                && Members.task(local.substring(0, local.length() - owner.length() - 1), project);
    }

    private @Nullable JsonNode find(final String alias) throws Failure {
        return admin.find(Ask.of(MatrixRoutes.ROOM_OF_ALIAS, alias));
    }

    private String person() {
        return "@" + login + ":" + server;
    }

    private String porelo() {
        return "@" + Administrator.ADMIN + "." + login + ":" + server;
    }

    private static boolean in(final Map<String, String> members, final String id) {
        return RoomMembers.in(members.getOrDefault(id, ""));
    }

    private static boolean banned(final Map<String, String> members, final String id) {
        return "ban".equals(members.get(id));
    }
}
