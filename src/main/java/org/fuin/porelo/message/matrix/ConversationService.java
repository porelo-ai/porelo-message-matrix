package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.LoginRooms.checkRoom;
import static org.fuin.porelo.message.matrix.LoginRooms.login;
import static org.fuin.porelo.message.matrix.LoginRooms.resolveRoom;
import static org.fuin.porelo.message.matrix.Place.client;
import static org.fuin.porelo.message.matrix.PollPositions.forgetPosition;
import static org.fuin.porelo.message.matrix.PollPositions.pollWait;
import static org.fuin.porelo.message.matrix.ProjectAccounts.derivedAccount;
import static org.fuin.porelo.message.matrix.ProjectAccounts.displayName;
import static org.fuin.porelo.message.matrix.ProjectAccounts.loginId;
import static org.fuin.porelo.message.matrix.ProjectAccounts.withLogin;
import static org.fuin.porelo.message.matrix.RoomMembership.joinRoom;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The lifecycle of a conversation within a project, such as a plan's, on the machine's homeserver
 * behind its gate: a room of its own with a relay of its own for each login, apart from every other
 * room of the project.
 */
final class ConversationService {

    /** What a verb with {@code --conversation} is asked. */
    sealed interface Request extends Lifecycle.Request {

        Conversation conversation();

        @Nullable String login();

        @Override
        default String project() {
            return conversation().project();
        }
    }

    /** {@code setup}: the room and this login's relay. */
    record Setup(Conversation conversation, @Nullable String login, boolean loopbackOnly)
            implements Request {}

    /** {@code enroll}: a task's account in the room, with the nickname it shows. */
    record Enroll(
            Conversation conversation,
            String task,
            @Nullable String display,
            @Nullable String login,
            boolean loopbackOnly)
            implements Request {}

    /** {@code retire}: a task's account out of the room. */
    record Retire(Conversation conversation, String task, @Nullable String login)
            implements Request {}

    /** {@code join}: another login of the machine let into the room. */
    record Join(
            Conversation conversation, String person, @Nullable String login, boolean loopbackOnly)
            implements Request {}

    /** {@code part}: another login of the machine taken out of the room. */
    record Part(
            Conversation conversation, String person, @Nullable String login, boolean loopbackOnly)
            implements Request {}

    /** {@code members}: who is in the room. */
    record MembersOf(Conversation conversation, @Nullable String login, boolean loopbackOnly)
            implements Request {}

    /** {@code close}: the conversation ended, its room kept to read. */
    record Close(Conversation conversation, @Nullable String login, boolean loopbackOnly)
            implements Request {}

    /** The conversation closed: its room stands, read-only. */
    record Closed(String room) implements Lifecycle.Answer {}

    private static final String NO_SECRETS = "the account's secrets from setup are missing";

    private final Held held;

    private final StateDirectory home;

    ConversationService(final Held held, final StateDirectory home) {
        this.held = held;
        this.home = home;
    }

    /** The answer Porelo keeps, for the conversation on the gate {@code settings} name. */
    Lifecycle.Answer answer(final Request request, final Settings settings) throws Failure {
        if (!settings.hosted()) {
            throw new Failure(
                    Exit.CONFIG,
                    "a conversation is kept on the machine's homeserver behind its gate, and the"
                            + " settings name another");
        }
        final String login = login(request.login(), held);
        return switch (request) {
            case Setup setup -> setup(setup.conversation(), settings, login);
            case Enroll enroll -> enroll(enroll, settings, login);
            case Retire retire -> retire(retire, settings, login);
            case Join join -> join(join, settings, login);
            case Part part -> part(part, settings, login);
            case MembersOf members -> members(members, settings, login);
            case Close close -> close(close, settings, login);
        };
    }

    /** Where a verb after {@code setup} acts: as the login's own account. */
    private record Reached(
            URI url, MatrixClient nobody, MatrixClient asLogin, String server, String alias) {}

    private Reached reached(
            final Conversation conversation, final Settings settings, final String login)
            throws Failure {
        final URI url = Objects.requireNonNull(settings.homeserver());
        final MatrixClient nobody = client(url);
        final MatrixClient asLogin = nobody.as(held.required(Config.ADMIN_TOKEN, NO_SECRETS));
        final String server = AdminRoom.server(loginId(nobody, asLogin, login));
        return new Reached(url, nobody, asLogin, server, conversation.alias(server));
    }

    private SetupService.Answer setup(
            final Conversation conversation, final Settings settings, final String login)
            throws Failure {
        final URI url = Objects.requireNonNull(settings.homeserver());
        final MatrixClient nobody = client(url);
        final String kept = held.machineSecret();
        final String secret = kept == null || kept.isBlank() ? Accounts.secret() : kept;
        final boolean first = !secret.equals(kept);
        final Accounts.Session own;
        try {
            own = SetupService.loginAccount(nobody, login, secret, held.adminToken());
        } catch (final MatrixClient.Unsettled failure) {
            if (!first) {
                throw failure;
            }
            // The account may stand, and only this secret signs it in: the next setup does, with
            // the secret kept.
            FailedTries.tell(
                    "whether the login's account was made is not known: " + failure.getMessage());
            return new SetupService.Answer.NotAdmitted(
                    new SetupService.LoginAccount("", secret, login), login, null, null, null);
        }
        final SetupService.LoginAccount account =
                new SetupService.LoginAccount(own.accessToken(), secret, login);
        try {
            return admitted(conversation, settings, account, nobody, own);
        } catch (final Failure failure) {
            if (!first) {
                throw failure;
            }
            // The secret just made must reach Porelo, or the account is lost to it; the next
            // setup, with the secret kept, says what is wrong.
            return new SetupService.Answer.NotAdmitted(
                    account,
                    login,
                    own.userId(),
                    conversation.alias(AdminRoom.server(own.userId())),
                    failure instanceof ProjectRoom.Foreign ? failure.getMessage() : null);
        }
    }

    private SetupService.Answer admitted(
            final Conversation conversation,
            final Settings settings,
            final SetupService.LoginAccount account,
            final MatrixClient nobody,
            final Accounts.Session own)
            throws Failure {
        final URI url = Objects.requireNonNull(settings.homeserver());
        final MatrixClient asLogin = nobody.as(own.accessToken());
        displayName(nobody, own, "Porelo (administrator)");
        final String room = gate(asLogin, "open", conversation);
        asLogin.post(Ask.of(MatrixRoutes.JOIN, room), MatrixClient.JSON.createObjectNode());
        checkRoom(asLogin, conversation.alias(AdminRoom.server(own.userId())), room);
        final Accounts.Session relay =
                derivedAccount(
                        nobody,
                        conversation.relay(account.login()),
                        account.machineSecret(),
                        held.accessToken());
        displayName(nobody, relay, "Porelo (delivery)");
        joinRoom(asLogin, room, relay, nobody);
        SetupService.forgetAPositionFromRoomsLeft(home, nobody, relay);
        return new SetupService.Answer.Admitted(
                account,
                withLogin(settings.environment(url, relay.accessToken()), account.login()),
                room,
                SetupService.reaches(url),
                account.login());
    }

    /** The gate's own request: the conversation opened or closed, and its room. */
    static String gate(
            final MatrixClient asLogin, final String verb, final Conversation conversation)
            throws Failure {
        final ObjectNode body =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("project", conversation.project())
                        .put("conversation", conversation.name());
        final MatrixClient.Answer answer =
                asLogin.exchange(Ask.of(MatrixRoutes.CONVERSATION, verb), body);
        final String what =
                "the conversation " + conversation.name() + " of " + conversation.project();
        if (answer.status() == 200) {
            return Place.roomId(answer.body(), what);
        }
        if (GateService.CLOSED.equals(answer.errcode())) {
            throw new Failure(Exit.CONFIG, what + " has ended, and is only read from now on");
        }
        if (GateService.TASKS_LEFT.equals(answer.errcode())) {
            throw new Failure(
                    Exit.CONFIG, what + " still has a task in it: retire its tasks, then close it");
        }
        final String said = answer.body().path("error").asText("");
        if (answer.status() == 403
                && GateService.FOREIGN_ROOM.equals(answer.errcode())
                && !said.isBlank()) {
            throw new ProjectRoom.Foreign(
                    Refusal.clean(said, List.of(asLogin.config().accessToken())));
        }
        if (answer.status() == 403) {
            throw new Failure(
                    Exit.CONFIG,
                    "the gate does not let this login "
                            + verb
                            + " "
                            + what
                            + ": another login made it, or this one was taken out ("
                            + answer.refusal()
                            + ")");
        }
        if (answer.status() == 404) {
            throw new Failure(
                    Exit.CONFIG,
                    "M_NOT_FOUND".equals(answer.errcode())
                            ? what + " does not exist (" + answer.refusal() + ")"
                            : "the gate of this machine's homeserver keeps no conversations ("
                                    + answer.refusal()
                                    + "): it needs the version of this transport");
        }
        throw new Failure(
                answer.status() == 429 || answer.status() >= 500 ? Exit.TEMPORARY : Exit.PROTOCOL,
                "asking the gate to " + verb + " " + what + " answered " + answer.refusal());
    }

    private EnrollService.Answer enroll(
            final Enroll request, final Settings settings, final String login) throws Failure {
        final Conversation conversation = request.conversation();
        final String task = request.task();
        EnrollService.refuseANameNoTask(conversation.project(), task);
        final String secret = held.required(Config.MACHINE_SECRET, NO_SECRETS);
        final Reached at = reached(conversation, settings, login);
        final String room = openRoom(at);
        final String localpart = task + "." + login;
        refuseInAnotherRoom(at, localpart, room);
        final Accounts.Session account = derivedAccount(at.nobody(), localpart, secret, null);
        displayName(at.nobody(), account, request.display() == null ? task : request.display());
        joinRoom(at.asLogin(), room, account, at.nobody());
        // retire takes it out of the room and frees its name, so Porelo retires it when it stops.
        return new EnrollService.Answer(
                withLogin(settings.environment(at.url(), account.accessToken()), login),
                account.userId(),
                true);
    }

    private RetireService.Answer retire(
            final Retire request, final Settings settings, final String login) throws Failure {
        final Conversation conversation = request.conversation();
        EnrollService.refuseANameNoTask(conversation.project(), request.task());
        final String secret = held.required(Config.MACHINE_SECRET, NO_SECRETS);
        final Reached at = reached(conversation, settings, login);
        final String room = resolveRoom(at.asLogin(), at.alias());
        final String localpart = request.task() + "." + login;
        if (Accounts.available(at.nobody(), localpart)) {
            return new RetireService.Answer();
        }
        refuseInAnotherRoom(at, localpart, room);
        Accounts.retire(
                at.nobody(),
                localpart,
                Accounts.password(secret, localpart),
                held.accessToken(),
                room);
        return new RetireService.Answer();
    }

    /**
     * Refuses a task account another of Porelo's rooms has or has invited, before its sessions end:
     * two projects whose names run together give two tasks one name, and a task is in one
     * conversation alone. This login invites each of its tasks, so it is in every such room.
     */
    private static void refuseInAnotherRoom(
            final Reached at, final String localpart, final String room) throws Failure {
        final String id = "@" + localpart + ":" + at.server();
        for (final JsonNode joined :
                at.asLogin().get(Ask.of(MatrixRoutes.JOINED_ROOMS)).path("joined_rooms")) {
            final String other = joined.asText("");
            if (other.equals(room)) {
                continue;
            }
            final JsonNode member =
                    at.asLogin().find(Ask.of(MatrixRoutes.STATE_OF, other, "m.room.member", id));
            if (member == null || !RoomMembers.in(member.path("membership").asText(""))) {
                continue;
            }
            final String alias = alias(at.asLogin(), other);
            if (alias.startsWith("#porelo-")) {
                throw new Failure(
                        Exit.CONFIG,
                        id
                                + " is in "
                                + alias
                                + ", not only in "
                                + at.alias()
                                + ": a task is in one conversation, and it is left as it is");
            }
        }
    }

    private static String alias(final MatrixClient asAccount, final String room) throws Failure {
        final JsonNode canonical =
                asAccount.find(Ask.of(MatrixRoutes.STATE, room, "m.room.canonical_alias"));
        return canonical == null ? "" : canonical.path("alias").asText("");
    }

    /** The conversation's room, this login in it, while it has not ended. */
    private static String openRoom(final Reached at) throws Failure {
        final String room = resolveRoom(at.asLogin(), at.alias());
        checkRoom(at.asLogin(), at.alias(), room);
        if (at.asLogin().find(Ask.of(MatrixRoutes.STATE, room, Conversation.CLOSED)) != null) {
            throw new Failure(Exit.CONFIG, at.alias() + " has ended, and is only read from now on");
        }
        return room;
    }

    private JoinService.Answer join(final Join request, final Settings settings, final String login)
            throws Failure {
        // This login too: who started a plan opens its chat from here the first time.
        final String person = Login.name(request.person());
        final Reached at = reached(request.conversation(), settings, login);
        final String room = openRoom(at);
        final Map<String, String> members = RoomMembers.members(at.asLogin(), room);
        final String id = "@" + person + ":" + at.server();
        for (final String each :
                List.of(id, "@" + Administrator.ADMIN + "." + person + ":" + at.server())) {
            if (!RoomMembers.in(members.getOrDefault(each, ""))) {
                RoomMembers.invite(at.asLogin(), room, each);
            }
        }
        return new JoinService.Answer.Invited(
                JoinService.Where.of(at.url()),
                id,
                at.alias(),
                id
                        + " is invited into "
                        + at.alias()
                        + ": sign in with \"Your login on this host\", which needs no password and"
                        + " makes the account where there is none, and accept the invitation.");
    }

    private PartService.Answer part(final Part request, final Settings settings, final String login)
            throws Failure {
        final String person = another(request.person(), login);
        final Reached at = reached(request.conversation(), settings, login);
        final String room = resolveRoom(at.asLogin(), at.alias());
        checkRoom(at.asLogin(), at.alias(), room);
        final List<String> removed =
                RoomMembers.takeOut(
                        at.asLogin(),
                        room,
                        RoomMembers.members(at.asLogin(), room),
                        at.alias(),
                        "Taken out of the conversation",
                        "accounts of " + person,
                        now -> RoomMembers.accounts(now, Set.of(person), Set.of(), at.server()));
        return removed.isEmpty()
                ? new PartService.Answer.Absent()
                : new PartService.Answer.Removed("@" + person + ":" + at.server());
    }

    private static String another(final String person, final String login) throws Failure {
        if (Login.name(person).equals(login)) {
            throw new Failure(
                    Exit.CONFIG,
                    "'" + person + "' is this login, which setup brings into its conversation");
        }
        return person;
    }

    private MembersService.Answer members(
            final MembersOf request, final Settings settings, final String login) throws Failure {
        final Conversation conversation = request.conversation();
        final String token = Objects.requireNonNullElse(held.adminToken(), "").strip();
        if (token.isEmpty()) {
            return new MembersService.Answer(null, List.of());
        }
        final Reached at = reached(conversation, settings, login);
        return MembersService.membersIn(
                at.asLogin(),
                at.server(),
                conversation.project(),
                login,
                at.alias(),
                "@" + conversation.relay(login) + ":" + at.server());
    }

    private Closed close(final Close request, final Settings settings, final String login)
            throws Failure {
        final Conversation conversation = request.conversation();
        final Reached at = reached(conversation, settings, login);
        gate(at.asLogin(), "close", conversation);
        final String relay = "@" + conversation.relay(login) + ":" + at.server();
        final ClearReport report = new ClearReport();
        forgetPosition(
                home.path(),
                PositionStore.key(at.nobody().config(), relay),
                relay,
                report,
                pollWait());
        final List<ClearReport.Kept> kept = report.answer().kept();
        if (!kept.isEmpty()) {
            throw new Failure(Exit.TEMPORARY, "close again: " + kept.getFirst().why());
        }
        return new Closed(at.alias());
    }

    /** One of a project's conversations, open or ended, and its room. */
    record Standing(Conversation conversation, String room) {}

    /** The project's conversations {@code asLogin} is in, open or ended. */
    static List<Standing> standing(
            final MatrixClient asLogin, final String server, final String project) throws Failure {
        final List<Standing> found = new ArrayList<>();
        for (final JsonNode joined :
                asLogin.get(Ask.of(MatrixRoutes.JOINED_ROOMS)).path("joined_rooms")) {
            final String room = joined.asText("");
            final Conversation conversation =
                    Conversation.read(project, server, alias(asLogin, room));
            if (conversation != null) {
                found.add(new Standing(conversation, room));
            }
        }
        return found;
    }
}
