package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * A project's room behind the host's gate, kept or dropped as the homeserver's administrator: no
 * person's Porelo needs to run, and no client can make or take the room.
 */
final class KeepRoomService {

    /** How often the room is read again while an account taken out is still in. */
    private static final int ROUNDS = 5;

    private static final String REASON = "The project left this host";

    private static final String NOT_NAMED = "No longer among the project's persons";

    /** The display name the host passes for one of its persons, by the person's login. */
    record DisplayName(String login, String name) {}

    /**
     * The project's room kept with exactly {@code persons}, the sorted logins, each named in {@code
     * names} given that display name, by the administrator whose token Porelo holds.
     */
    record KeepRequest(
            String project, List<String> persons, List<DisplayName> names, String adminToken) {

        KeepRequest {
            persons = List.copyOf(persons);
            names = List.copyOf(names);
        }

        /** The names by login, as they are given. */
        Map<String, String> byLogin() {
            final Map<String, String> byLogin = new TreeMap<>();
            names.forEach(name -> byLogin.put(name.login(), name.name()));
            return byLogin;
        }

        /** Names the project and its persons, never the token. */
        @Override
        public String toString() {
            return "KeepRequest[project=" + project + ", persons=" + persons + "]";
        }
    }

    /** The project's room dropped, by the administrator whose token Porelo holds. */
    record DropRequest(String project, String adminToken) {

        /** Names the project, never the token. */
        @Override
        public String toString() {
            return "DropRequest[project=" + project + "]";
        }
    }

    /**
     * The room kept: its alias and conversation, whether it was made now, and who came and went.
     */
    record Kept(
            String room,
            String conversation,
            boolean createdRoom,
            List<String> invited,
            List<String> removed) {

        Kept {
            invited = List.copyOf(invited);
            removed = List.copyOf(removed);
        }
    }

    /** The room dropped: its alias, whether there was one to delete, and who was taken out. */
    record Dropped(String room, boolean deleted, List<String> removed) {

        Dropped {
            removed = List.copyOf(removed);
        }
    }

    /** What keeping a room's members changed: who was invited and who taken out, in order. */
    record Changes(List<String> invited, List<String> removed) {

        Changes {
            invited = List.copyOf(invited);
            removed = List.copyOf(removed);
        }
    }

    private record AdminSession(MatrixClient client, String id, String server) {
        String alias(final String project) {
            return ProjectRoom.alias(project, server);
        }

        @Nullable String room(final String project) throws Failure {
            final JsonNode found =
                    client.find(
                            "/_matrix/client/v3/directory/room/"
                                    + MatrixClient.segment(alias(project)));
            return found == null
                    ? null
                    : ProjectRoom.ours(client, id, alias(project), found.path("room_id").asText());
        }
    }

    private final MatrixClient nobody;

    private final Administrator.Retake retake;

    private final Path home;

    /**
     * On the homeserver {@code nobody} reaches, its administrator taken back by {@code retake}
     * where it was just restored; {@code home} is the homeserver's directory, where the names given
     * are kept.
     */
    KeepRoomService(final MatrixClient nobody, final Administrator.Retake retake, final Path home) {
        this.nobody = nobody;
        this.retake = retake;
        this.home = home;
    }

    /** The room made where there is none, and its members made what the request names. */
    Kept keep(final KeepRequest request) throws Failure {
        final AdminSession admin = administrator(request.adminToken());
        final String project = request.project();
        final String alias = admin.alias(project);
        final String existing = admin.room(project);
        final String room =
                existing == null
                        ? ProjectRoom.room(admin.client(), admin.id(), project, admin.server())
                        : existing;
        final Changes changes =
                keepTo(
                        admin.client(),
                        room,
                        alias,
                        admin.server(),
                        request.persons(),
                        request.byLogin(),
                        home);
        final List<String> removed = new ArrayList<>(changes.removed());
        removed.addAll(outOfConversations(admin, project, request.persons()));
        return new Kept(alias, room, existing == null, changes.invited(), removed);
    }

    /**
     * Every account of a login the project no longer names taken out of the project's
     * conversations, ended ones too; nobody is invited there.
     */
    private static List<String> outOfConversations(
            final AdminSession admin, final String project, final List<String> persons)
            throws Failure {
        final Set<String> kept = Set.copyOf(persons);
        final List<String> removed = new ArrayList<>();
        for (final JsonNode joined :
                admin.client().get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(joined.asText());
            final JsonNode canonical = admin.client().find(path + "/state/m.room.canonical_alias");
            final String alias = canonical == null ? "" : canonical.path("alias").asText("");
            if (Conversation.read(project, admin.server(), alias) != null) {
                removed.addAll(
                        takeOut(
                                admin.client(),
                                path,
                                KeepRoom.members(admin.client(), path),
                                alias,
                                NOT_NAMED,
                                "accounts of logins dropped",
                                now -> left(now, kept, admin.server())));
            }
        }
        return removed;
    }

    /**
     * Everybody out, then the room with its alias and conversation. Nobody's account goes: a
     * deactivated name stays taken, and a person keeps their accounts for other projects.
     */
    Dropped drop(final DropRequest request) throws Failure {
        final AdminSession admin = administrator(request.adminToken());
        final String alias = admin.alias(request.project());
        final String room = admin.room(request.project());
        if (room == null) {
            return new Dropped(alias, false, List.of());
        }
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(room);
        final List<String> removed =
                takeOut(
                        admin.client(),
                        path,
                        KeepRoom.members(admin.client(), path),
                        alias,
                        REASON,
                        "members",
                        members -> everybodyBut(admin.id(), members));
        AdminRoom.of(admin.client(), admin.id()).deleteRoom(room);
        return new Dropped(alias, true, removed);
    }

    private AdminSession administrator(final String token) throws Failure {
        final Accounts.Session session = Administrator.session(nobody, token, "", retake);
        final String server = AdminRoom.server(session.userId());
        if (!session.userId().equals("@" + Administrator.ADMIN + ":" + server)) {
            throw new Failure(
                    Exit.CONFIG, "the token on stdin is not the homeserver administrator's");
        }
        return new AdminSession(nobody.as(session.accessToken()), session.userId(), server);
    }

    /** The provisioning accounts first, so none invites its tasks back. */
    private static List<String> everybodyBut(
            final String administrator, final Map<String, String> members) {
        final List<String> first = new ArrayList<>();
        final List<String> then = new ArrayList<>();
        members.forEach(
                (id, membership) -> {
                    if (KeepRoom.in(membership) && !id.equals(administrator)) {
                        (id.startsWith("@" + Administrator.ADMIN + ".") ? first : then).add(id);
                    }
                });
        first.addAll(then);
        return first;
    }

    /**
     * Declarative and idempotent: invites each listed login's own account and
     * {@code @porelo.<login>} not yet invited or joined, then kicks every account of each login
     * ever in the room the list no longer names, {@code @porelo.<login>} first. Refused before
     * anything is done for a listed login banned from the room.
     */
    static Changes keepTo(
            final MatrixClient asMaker,
            final String room,
            final String alias,
            final String server,
            final List<String> logins)
            throws Failure {
        return keepTo(asMaker, room, alias, server, logins, Map.of(), Path.of("/nonexistent"));
    }

    /**
     * As {@link #keepTo(MatrixClient, String, String, String, List)}, each named login's account
     * given its name after the ban check and before it is invited, so its invitation shows it.
     */
    static Changes keepTo(
            final MatrixClient asMaker,
            final String room,
            final String alias,
            final String server,
            final List<String> logins,
            final Map<String, String> names,
            final Path home)
            throws Failure {
        final String path = "/_matrix/client/v3/rooms/" + MatrixClient.segment(room);
        final List<String> listed = new ArrayList<>(new TreeSet<>(logins));
        final Set<String> kept = new TreeSet<>(listed);
        final Map<String, String> members = KeepRoom.members(asMaker, path);
        for (final String other : listed) {
            for (final String id : List.of("@" + other + ":" + server, porelo(other, server))) {
                if ("ban".equals(members.get(id))) {
                    throw new Failure(
                            Exit.CONFIG,
                            id
                                    + " is banned from "
                                    + alias
                                    + "; a person with the power to do so lifts the ban, and the"
                                    + " room's next keeping invites it");
                }
            }
        }

        Names.give(asMaker, server, names, home);

        final List<String> invited = new ArrayList<>();
        for (final String other : listed) {
            for (final String id : List.of("@" + other + ":" + server, porelo(other, server))) {
                if (!KeepRoom.in(members.getOrDefault(id, ""))) {
                    asMaker.post(
                            path + "/invite",
                            MatrixClient.JSON.createObjectNode().put("user_id", id));
                    invited.add(id);
                }
            }
        }
        return new Changes(
                invited,
                takeOut(
                        asMaker,
                        path,
                        members,
                        alias,
                        NOT_NAMED,
                        "accounts of logins dropped",
                        now -> left(now, kept, server)));
    }

    /**
     * Kicks whoever {@code left} says of {@code read} is still in, reading the room again until
     * nobody is, so an account one of them invited meanwhile goes too; 75 after {@value #ROUNDS}
     * rounds.
     */
    static List<String> takeOut(
            final MatrixClient asMaker,
            final String path,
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
                    asMaker.post(
                            path + "/kick",
                            MatrixClient.JSON
                                    .createObjectNode()
                                    .put("user_id", id)
                                    .put("reason", reason));
                    removed.add(id);
                } catch (final Failure failure) {
                    // One that left by itself meanwhile is refused a kick; the room read next says.
                    if (failure.exitCode() != Exit.NOT_PERMITTED) {
                        throw failure;
                    }
                }
            }
            still = left.apply(KeepRoom.members(asMaker, path));
        }
        return removed;
    }

    /**
     * The accounts in the room of every login ever in it that is not kept, read anew each round, so
     * a login a dropped one invited meanwhile is taken out too.
     */
    private static List<String> left(
            final Map<String, String> members, final Set<String> kept, final String server) {
        final Set<String> dropped = logins(members, server);
        dropped.removeAll(kept);
        return accounts(members, dropped, kept, server);
    }

    /**
     * Every login ever in the room, including one whose provisioning account already left. The last
     * dot separates the login from a task or relay name that may itself hold dots.
     */
    static Set<String> logins(final Map<String, String> members, final String server) {
        final Set<String> logins = new TreeSet<>();
        for (final String id : members.keySet()) {
            final String login = Login.owner(id, server);
            if (login != null) {
                logins.add(login);
            }
        }
        return logins;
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
                if (!KeepRoom.in(member.getValue()) || !Login.owns(login, id, server)) {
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
