package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * How busy-room counts a task's answers: each event once, and a double answer named so its cause
 * can be told. Compiled and run only with the Maven profile {@code rehearsal}, as the rehearsal is.
 */
class RoomRehearsalTest {

    private static final String PERSON = "@bob:x";
    private static final RoomRehearsal.Task PI =
            new RoomRehearsal.Task("pi", "@pi.bob:x", "Agent Pi");
    private static final RoomRehearsal.Task PI_TWO =
            new RoomRehearsal.Task("pi-two", "@pi-two.bob:x", "Agent Pi-Two");
    private static final RoomRehearsal.Task CORE =
            new RoomRehearsal.Task("core", "@core.bob:x", "Agent Core");
    private static final List<RoomRehearsal.Task> TASKS = List.of(PI, PI_TWO, CORE);
    private static final Pattern ASKED = Pattern.compile("answer with (\\S+)");
    private static final String SESSION = "session-marker-0123456789abcdef";

    /** What a line is: its text and its marks. */
    private record Line(String text, List<String> mentions) {}

    /** Which tasks answer a line; by default those porelo wakes for it. */
    @FunctionalInterface
    private interface Answering {
        List<RoomRehearsal.Task> answer(Line line);
    }

    /** Which tasks' records get a line; by default every task. */
    @FunctionalInterface
    private interface Delivering {
        boolean reaches(RoomRehearsal.Task task, Line line);
    }

    /**
     * A room whose tasks answer as {@code answering} says, after {@code lag} reads of the room,
     * with the nonce the line asked for; each task's record holds what {@code delivering} lets
     * reach it.
     */
    private static class FakeRoom implements RoomRehearsal.Room {

        final Map<String, List<JsonNode>> rooms = new HashMap<>();
        final Map<String, Set<String>> logs = new HashMap<>();
        final Set<String> members = new HashSet<>(Set.of(PERSON));
        Answering answering = FakeRoom::woken;
        Delivering delivering = (task, line) -> true;
        int lag;
        boolean pagesOverlap;
        java.util.function.UnaryOperator<String> answerTail = nonce -> "";
        private final List<Runnable> pending = new ArrayList<>();
        private int reads;
        private int next;

        FakeRoom() {
            TASKS.forEach(task -> members.add(task.account()));
        }

        /** The tasks porelo wakes for a line. */
        static List<RoomRehearsal.Task> woken(final Line line) {
            if (line.text().startsWith("order ")) {
                return List.of();
            }
            final String head =
                    line.text().contains(":")
                            ? line.text().substring(0, line.text().indexOf(':'))
                            : "";
            if (line.mentions().contains("@room") || head.contains("All agents")) {
                return TASKS;
            }
            final List<RoomRehearsal.Task> pilled =
                    TASKS.stream().filter(t -> line.mentions().contains(t.account())).toList();
            if (!pilled.isEmpty()) {
                return pilled;
            }
            final List<RoomRehearsal.Task> named =
                    TASKS.stream()
                            .filter(task -> List.of(head.split(", ")).contains(task.display()))
                            .toList();
            return named.isEmpty() ? TASKS : named;
        }

        @Override
        public String say(final String room, final String text, final List<String> mentions) {
            return line(room, new Line(text, mentions));
        }

        private String line(final String room, final Line line) {
            final String event = add(room, PERSON, line.text());
            for (final RoomRehearsal.Task task : TASKS) {
                if (delivering.reaches(task, line)) {
                    logs.computeIfAbsent(task.name(), n -> new HashSet<>())
                            .add(RoomRehearsal.messageId(event));
                }
            }
            final Matcher asked = ASKED.matcher(line.text());
            final String nonce = asked.find() ? asked.group(1) : "";
            for (final RoomRehearsal.Task task : answering.answer(line)) {
                pending.add(() -> add(room, task.account(), "done " + nonce + answerTail.apply(nonce)));
            }
            return event;
        }

        String add(final String room, final String sender, final String text) {
            final String event = "$e" + next++;
            rooms.computeIfAbsent(room, r -> new ArrayList<>())
                    .add(
                            MatrixClient.JSON
                                    .createObjectNode()
                                    .put("type", "m.room.message")
                                    .put("event_id", event)
                                    .put("sender", sender)
                                    .put("origin_server_ts", 1_793_000_000_000L + next * 1000L)
                                    .set(
                                            "content",
                                            MatrixClient.JSON
                                                    .createObjectNode()
                                                    .put("msgtype", "m.text")
                                                    .put("body", text)));
            return event;
        }

        @Override
        public List<JsonNode> messages(final String room, final String back) {
            if (++reads > lag) {
                pending.forEach(Runnable::run);
                pending.clear();
                reads = 0;
            }
            final List<JsonNode> read = new ArrayList<>();
            for (final JsonNode event : rooms.getOrDefault(room, List.of())) {
                read.add(event);
                // Two pages read backwards that both hold a task's answer at their seam.
                if (pagesOverlap && !event.path("sender").asText().equals(PERSON)) {
                    read.add(event);
                }
            }
            return List.copyOf(read);
        }

        @Override
        public String scrub(final String text) {
            return text.replace(SESSION, "<session>");
        }

        @Override
        public Set<String> members(final String room) {
            return Set.copyOf(members);
        }

        String talkLog(final String task) {
            final StringBuilder log = new StringBuilder("AT EVENT PEER MESSAGE DETAIL\n");
            for (final String id : logs.getOrDefault(task, Set.of())) {
                log.append("2026-11-09T08:00:00Z delivered bob 20261109T080000000")
                        .append(id)
                        .append(" -\n");
            }
            return log.toString();
        }
    }

    private record Outcome(boolean held, String said) {}

    private static Outcome rehearse(final FakeRoom room) {
        return rehearse(room, TASKS);
    }

    private static Outcome rehearse(final FakeRoom room, final List<RoomRehearsal.Task> tasks) {
        return rehearse(room, tasks, Set.of());
    }

    private static Outcome rehearse(
            final FakeRoom room, final List<RoomRehearsal.Task> tasks, final Set<String> persons) {
        final long[] now = {0};
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final boolean held =
                new RoomRehearsal(
                                room,
                                "!room:x",
                                tasks,
                                persons,
                                room::talkLog,
                                Duration.ofSeconds(10),
                                Duration.ofSeconds(4),
                                () -> now[0],
                                () -> now[0] += Duration.ofSeconds(2).toNanos(),
                                new PrintStream(out, true, StandardCharsets.UTF_8))
                        .runAll();
        return new Outcome(held, out.toString(StandardCharsets.UTF_8));
    }

    /** Harm guarded: one answer read on two pages reported as a task answering twice. */
    @Test
    @DisplayName("An answer read on two pages of the room counts once")
    void anAnswerOnTwoPagesCountsOnce() {
        final FakeRoom room = new FakeRoom();
        room.pagesOverlap = true;

        final Outcome outcome = rehearse(room);

        assertThat(outcome.said())
                .as("one event is one answer")
                .doesNotContain("answered 2 times")
                .doesNotContain("answered twice");
        assertThat(outcome.said())
                .as("the scenarios that count one task's answers")
                .contains("OK   a head names one task", "OK   a pill alone names one task");
    }

    /** Harm guarded: a double answer reported with no way to tell its cause, or with a secret. */
    @Test
    @DisplayName(
            "A task answering twice fails, naming each answer by event, time and scrubbed text")
    void aTaskAnsweringTwiceFails() {
        final FakeRoom room = new FakeRoom();
        room.answering =
                line -> {
                    final List<RoomRehearsal.Task> woken = FakeRoom.woken(line);
                    return woken.size() == 1 ? List.of(woken.getFirst(), woken.getFirst()) : woken;
                };
        // The session across the cut at 60 characters, behind a line separator.
        room.answerTail = nonce -> "\u2028" + "x".repeat(50 - "done ".length() - nonce.length() - 1) + SESSION;

        final Outcome outcome = rehearse(room);

        final String fail =
                outcome.said()
                        .lines()
                        .filter(line -> line.startsWith("FAIL a head names one task"))
                        .findFirst()
                        .orElseThrow();
        final Matcher answers =
                Pattern.compile(
                                "it answered 2 times: (\\$e\\d+) at 2026-\\S+Z \"done \\S+[^\"]*\","
                                        + " (\\$e\\d+) at 2026-\\S+Z \"done ")
                        .matcher(fail);
        assertThat(answers.find()).as("both answers named in: " + fail).isTrue();
        assertThat(answers.group(1))
                .as("two events, not one counted twice")
                .isNotEqualTo(answers.group(2));
        assertThat(fail)
                .as("no part of the session, and no line separator")
                .doesNotContain("session-marker")
                .doesNotContain("\u2028");
    }

    /** Harm guarded: the rehearsal looks for a project room the gate never makes. */
    @Test
    @DisplayName("The rehearsed room is the conversation's, on the person's server")
    void theRoomIsTheConversations() {
        assertThat(RoomRehearsal.alias("demo", "rehearsal", "@ann:matrix.example"))
                .isEqualTo("#porelo-demo+rehearsal:matrix.example");
    }

    /** Harm guarded: a project with no conversation, or one no gate names, is rehearsed at all. */
    @Test
    @DisplayName("--project needs a conversation, named as the gate names one; --room takes none")
    void aProjectNeedsAConversation() {
        final String[] socket = {"--socket", "/run/rehearsal-sample/client.sock"};
        for (final String[] args :
                List.of(
                        new String[] {"--project", "demo"},
                        new String[] {"--project", "demo", "--conversation", "Rehearsal"},
                        new String[] {"--project", "demo", "--conversation", "a+b"},
                        new String[] {
                            "--room", "!r:x", "--conversation", "rehearsal", "--task", "a=@a.l:x=Agent A",
                            "--task", "b=@b.l:x=Agent B"
                        })) {
            final String[] all = concat(socket, args, new String[] {"--talk-log", "echo", "marker"});
            assertThat(code(all)).as(String.join(" ", args)).isEqualTo(Exit.USAGE);
        }
        assertThat(
                        code(
                                concat(
                                        socket,
                                        new String[] {
                                            "--project", "demo", "--conversation", "rehearsal"
                                        },
                                        new String[] {"--talk-log", "echo", "marker"})))
                .as("a project and its conversation")
                .isZero();
        assertThatCode(
                        () ->
                                RoomRehearsal.Arguments.parse(
                                        concat(
                                                socket,
                                                new String[] {
                                                    "--room", "!r:x", "--task", "a=@a.l:x=Agent A",
                                                    "--task", "b=@b.l:x=Agent B"
                                                },
                                                new String[] {"--talk-log", "echo", "marker"})))
                .as("the same room and tasks without a conversation are taken")
                .doesNotThrowAnyException();
    }

    private static int code(final String[] args) {
        try {
            final RoomRehearsal.Arguments given = RoomRehearsal.Arguments.parse(args);
            assertThat(given.conversation()).isEqualTo("rehearsal");
            return 0;
        } catch (final Failure failure) {
            return failure.exitCode();
        }
    }

    private static String[] concat(final String[]... parts) {
        final List<String> all = new ArrayList<>();
        for (final String[] part : parts) {
            all.addAll(List.of(part));
        }
        return all.toArray(String[]::new);
    }
}
