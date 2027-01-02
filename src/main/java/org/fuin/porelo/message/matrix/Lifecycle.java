package org.fuin.porelo.message.matrix;

import java.io.InputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.messaging.transport.ClearAnswer;
import org.fuin.porelo.contracts.messaging.transport.CloseAnswer;
import org.fuin.porelo.contracts.messaging.transport.EnrollAnswer;
import org.fuin.porelo.contracts.messaging.transport.JoinAnswer;
import org.fuin.porelo.contracts.messaging.transport.Kept;
import org.fuin.porelo.contracts.messaging.transport.Member;
import org.fuin.porelo.contracts.messaging.transport.MembersAnswer;
import org.fuin.porelo.contracts.messaging.transport.PartAnswer;
import org.fuin.porelo.contracts.messaging.transport.RetireAnswer;
import org.fuin.porelo.contracts.messaging.transport.SetupAnswer;
import org.fuin.porelo.contracts.messaging.transport.Where;

/**
 * The verbs by which Porelo has the transport make what a project's conversation needs on this
 * machine's homeserver, behind its gate - {@code setup}, {@code enroll}, {@code retire}, {@code
 * join}, {@code part}, {@code members} and {@code close}, each with {@code --conversation} - and
 * take a login's accounts out of a project's conversations again, {@code clear}. Porelo hands each
 * the project's settings and the secrets it kept on stdin, which {@link Input} turns into the
 * settings and the environment read here, and keeps what it prints without reading it. Each verb's
 * use case is its service's; this is the dispatch and the option parsing.
 */
final class Lifecycle {

    /** A verb's options, checked: each verb's service takes its own, holding only what it uses. */
    sealed interface Request permits ClearService.Request, ConversationService.Request {

        String project();

        /** Whether the project may reach only this machine's loopback; never for some verbs. */
        default boolean loopbackOnly() {
            return false;
        }
    }

    /** What a verb's service answers; only {@link #written} turns it into what Porelo keeps. */
    sealed interface Answer
            permits SetupService.Answer,
                    EnrollService.Answer,
                    RetireService.Answer,
                    JoinService.Answer,
                    PartService.Answer,
                    ClearService.Answer,
                    MembersService.Answer,
                    ConversationService.Closed {}

    static final List<String> VERBS =
            List.of("setup", "enroll", "retire", "join", "part", "clear", "members", "close");

    private Lifecycle() {}

    static void run(
            final String verb,
            final List<String> args,
            final Map<String, String> env,
            final InputStream in,
            final PrintStream out)
            throws Failure {
        final Request options = LifecycleOptions.request(verb, args);
        final Settings read = Settings.read(in);
        // clear takes out what a login left, and so runs where the homeserver is gone too.
        final Settings settings =
                options instanceof ConversationService.Request
                        ? read.behindTheGate(Path.of(Describe.CLIENT_SOCKET))
                        : read;
        // An offline project may reach this machine's loopback and nothing else - refused before
        // any request.
        if (options.loopbackOnly()
                && settings.homeserver() != null
                && !loopback(settings.homeserver())) {
            throw new Failure(
                    Exit.CONFIG,
                    "the project may reach only this machine's loopback, and its homeserver is "
                            + Config.shown(settings.homeserver()));
        }
        out.println(
                written(answer(options, settings, Held.from(env), () -> StateDirectory.of(env))));
    }

    /** The verb's service, given its own request. */
    static Answer answer(
            final Request request,
            final Settings settings,
            final Held held,
            final StateDirectory state)
            throws Failure {
        return switch (request) {
            case ClearService.Request clear ->
                    new ClearService(held, state).answer(clear, settings);
            case ConversationService.Request conversation ->
                    new ConversationService(held, state).answer(conversation, settings);
        };
    }

    /** The one line Porelo keeps of a verb's answer, its keys as its contract names them. */
    static String written(final Answer answer) {
        return document(answer).toJson();
    }

    private static WireRecord document(final Answer answer) {
        return switch (answer) {
            case SetupService.Answer.Admitted admitted ->
                    SetupAnswer.builder()
                            .admitted(true)
                            .account(account(admitted.account()))
                            .secrets(admitted.secrets())
                            .conversation(admitted.conversation())
                            .reaches(List.of(admitted.reaches()))
                            .login(admitted.login())
                            .build();
            case SetupService.Answer.NotAdmitted waiting ->
                    SetupAnswer.builder()
                            .admitted(false)
                            .account(account(waiting.account()))
                            .login(waiting.login())
                            .address(waiting.address())
                            .room(waiting.room())
                            .refused(waiting.refused())
                            .build();
            // Written only as true: absent says that a stop leaves the task in its room.
            case EnrollService.Answer enrolled ->
                    new EnrollAnswer(
                            enrolled.secrets(),
                            enrolled.address(),
                            enrolled.leaves() ? true : null);
            // Nothing to keep: the account is gone.
            case RetireService.Answer _ -> new RetireAnswer();
            case JoinService.Answer.Invited invited ->
                    new JoinAnswer(
                            where(invited.where()),
                            invited.user(),
                            invited.room(),
                            invited.shown());
            // Not in the room: nothing was done.
            case PartService.Answer.Absent _ -> new PartAnswer(null);
            case PartService.Answer.Removed removed -> new PartAnswer(removed.id());
            case ClearService.Answer cleared ->
                    new ClearAnswer(
                            cleared.removed(),
                            cleared.kept().stream()
                                    .map(each -> new Kept(each.what(), each.why()))
                                    .toList());
            case ConversationService.Closed closed -> new CloseAnswer(closed.room());
            case MembersService.Answer members ->
                    new MembersAnswer(
                            members.room(),
                            members.members().stream()
                                    .map(
                                            row ->
                                                    new Member(
                                                            row.id(),
                                                            row.shown(),
                                                            row.state(),
                                                            row.kind(),
                                                            row.task(),
                                                            row.login()))
                                    .toList());
        };
    }

    private static Map<String, String> account(final SetupService.LoginAccount account) {
        final Map<String, String> secrets = new LinkedHashMap<>();
        // None yet where it is not known whether the account was made.
        if (!account.adminToken().isEmpty()) {
            secrets.put(Config.ADMIN_TOKEN, account.adminToken());
        }
        secrets.put(Config.MACHINE_SECRET, account.machineSecret());
        secrets.put(Config.LOGIN, account.login());
        return secrets;
    }

    /** The port only where the homeserver is this machine's loopback, which a client forwards. */
    private static Where where(final JoinService.Where where) {
        return new Where(
                where.homeserver(),
                where.loopback(),
                where.loopback() ? (long) where.port() : null);
    }

    static boolean loopback(final URI url) {
        final String host = url.getHost();
        return "127.0.0.1".equals(host)
                || "localhost".equals(host)
                || MatrixClient.localhostName(host)
                || "[::1]".equals(host)
                || "::1".equals(host);
    }
}
