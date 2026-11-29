package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * {@code keep-room --project <project> --persons <login>,…} and {@code drop-room --project
 * <project>}: a project's room behind the host's gate, kept by the host's helper as the
 * homeserver's administrator. The command checks the project, the persons, their names on stdin and
 * the administrator's token, and reaches the homeserver behind the gate; what is done there is
 * {@link KeepRoomService}'s.
 */
final class KeepRoom {

    private KeepRoom() {}

    private record Options(String project, List<String> persons) {}

    static void run(
            final String verb,
            final List<String> args,
            final Map<String, String> env,
            final InputStream settings,
            final PrintStream out,
            final PrintStream err)
            throws Failure {
        final Options options = options(verb, args);
        // Checked before anything is looked at, so a bad name changes nothing.
        final Map<String, String> names =
                "keep-room".equals(verb) ? Names.read(settings, options.persons()) : Map.of();
        // Elsewhere nothing is started: the transport's package needs no homeserver of its own.
        if (!Expel.gated(env)) {
            throw new Failure(
                    Exit.NOT_PERMITTED, verb + " keeps a room behind a host's gate; none is here");
        }
        final String project = options.project();
        if (!GateRules.project(project)) {
            throw new Failure(Exit.CONFIG, verb + ": '" + project + "' is no project's name");
        }
        if (Lifecycle.DEFAULT_PROJECT.equals(project) && !"drop-room".equals(verb)) {
            throw new Failure(
                    Exit.CONFIG,
                    verb + " refused: the project " + project + " has no conversation, so no room");
        }
        final String token = env.get(Config.ADMIN_TOKEN);
        if (token == null || token.isBlank()) {
            throw new Failure(
                    Exit.CONFIG,
                    verb
                            + " needs the homeserver administrator's token among the secrets on stdin");
        }
        final MatrixClient nobody = Expel.behindGate(env);
        final KeepRoomService service =
                new KeepRoomService(
                        nobody,
                        Keep.retaking(nobody, env, null, err),
                        LocalHomeserver.directory(env));
        out.println(
                "keep-room".equals(verb)
                        ? json(
                                service.keep(
                                        new KeepRoomService.KeepRequest(
                                                project,
                                                options.persons(),
                                                names.entrySet().stream()
                                                        .map(
                                                                name ->
                                                                        new KeepRoomService
                                                                                .DisplayName(
                                                                                name.getKey(),
                                                                                name.getValue()))
                                                        .toList(),
                                                token)))
                        : json(service.drop(new KeepRoomService.DropRequest(project, token))));
    }

    /** The room kept, as the host's helper reads it. */
    static ObjectNode json(final KeepRoomService.Kept kept) {
        final ObjectNode json =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("room", kept.room())
                        .put("conversation", kept.conversation())
                        .put("created_room", kept.createdRoom());
        final var invited = json.putArray("invited");
        kept.invited().forEach(invited::add);
        final var removed = json.putArray("removed");
        kept.removed().forEach(removed::add);
        return json;
    }

    /** The room dropped, as the host's helper reads it. */
    static ObjectNode json(final KeepRoomService.Dropped dropped) {
        final ObjectNode json =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("room", dropped.room())
                        .put("deleted", dropped.deleted());
        final var removed = json.putArray("removed");
        dropped.removed().forEach(removed::add);
        return json;
    }

    private static Options options(final String verb, final List<String> args) throws Failure {
        final boolean keeps = "keep-room".equals(verb);
        final int size = keeps ? 4 : 2;
        if (args.size() != size
                || !"--project".equals(args.get(0))
                || keeps && !"--persons".equals(args.get(2))) {
            throw new Failure(
                    Exit.USAGE,
                    "usage: "
                            + verb
                            + " --project <project>"
                            + (keeps ? " --persons <login>,…" : ""));
        }
        return new Options(args.get(1), keeps ? persons(args.get(3)) : List.of());
    }

    /** The sorted logins kept in the room; an empty value is a project with no members. */
    private static List<String> persons(final String value) throws Failure {
        final Set<String> persons = new TreeSet<>();
        if (!value.isEmpty()) {
            for (final String name : value.split(",", -1)) {
                persons.add(Login.name(name));
            }
        }
        return List.copyOf(persons);
    }

    /** Every member of the room by id, with its membership. */
    static Map<String, String> members(final MatrixClient asMaker, final String path)
            throws Failure {
        final Map<String, String> members = new LinkedHashMap<>();
        for (final JsonNode event : asMaker.get(path + "/members").path("chunk")) {
            members.put(
                    event.path("state_key").asText(""),
                    event.path("content").path("membership").asText(""));
        }
        return members;
    }

    /** Whether a membership is in the room: joined, or invited. */
    static boolean in(final String membership) {
        return "join".equals(membership) || "invite".equals(membership);
    }
}
