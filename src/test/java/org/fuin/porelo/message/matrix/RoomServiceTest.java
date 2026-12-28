package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A person's conversation in one room: timeline identity and positions, with a local stand-in. */
class RoomServiceTest {

    @TempDir private Path dir;

    private Path state;

    /** A service on the stand-in, its token handed over as the vault would. */
    private RoomService service(final FakeHomeserver server) {
        state = dir.resolve("state");
        return new RoomService(entry -> "fixture-value", () -> state);
    }

    private static RoomService.Request request(
            final FakeHomeserver server, final RoomService.Verb verb, final Path file) {
        return new RoomService.Request(
                verb, "agent", "!room", file, false, java.net.URI.create(server.url()));
    }

    /** The lines a run printed, and its failure as the exit code it becomes. */
    private record Run(int exit, List<String> lines) {}

    private Run conversation(final RoomService service, final String verb, final String... file) {
        final FakeHomeserver server = this.server;
        final List<String> lines = new ArrayList<>();
        try {
            service.run(
                    request(
                            server,
                            RoomService.Verb.valueOf(verb.toUpperCase(java.util.Locale.ROOT)),
                            file.length == 0 ? null : Path.of(file[0])),
                    new RoomService.Lines() {
                        @Override
                        public void line(final String line) {
                            lines.add(line);
                        }

                        @Override
                        public boolean failed() {
                            return false;
                        }
                    });
            return new Run(Exit.OK, lines);
        } catch (final Failure failure) {
            return new Run(failure.exitCode(), lines);
        }
    }

    private FakeHomeserver server;

    /** A malformed event must never silently consume a new message's identity. */
    @ParameterizedTest
    @ValueSource(strings = {"m.text", "m.notice"})
    void aTextMessageNeedsAnEventId(final String type) throws Exception {
        final var event =
                MatrixClient.JSON.readTree(
                        "{\"type\":\"m.room.message\",\"content\":{\"msgtype\":\""
                                + type
                                + "\",\"body\":\"hello\"}}");
        assertThatThrownBy(() -> RoomService.messages("!room", List.of(event)))
                .as("a message without a server identity is a protocol failure")
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure ->
                                assertThat(failure.exitCode())
                                        .as("protocol refusal")
                                        .isEqualTo(Exit.PROTOCOL));
    }

    /** An edit must not become unread work or wake a waiting account. */
    @Test
    void anEditIsNotANewLine() throws Exception {
        final var event =
                MatrixClient.JSON.readTree(
                        "{\"event_id\":\"$edit\",\"type\":\"m.room.message\",\"content\":{\"msgtype\":\"m.text\",\"body\":\"hello\",\"m.relates_to\":{\"rel_type\":\"m.replace\"}}}");
        assertThat(RoomService.messages("!room", List.of(event)))
                .as("a replacement is skipped")
                .isEmpty();
    }

    /** The exclusion rules must retain every distinct normal text event in order. */
    @Test
    void textEventsAreKeptOnceWhileOtherRoomsAndNonTextAreSkipped() throws Exception {
        final var first =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("event_id", "$one")
                        .put("type", "m.room.message");
        first.putObject("content").put("msgtype", "m.text").put("body", "one");
        final var second = first.deepCopy().put("event_id", "$two");
        final var foreign =
                first.deepCopy().put("event_id", "$foreign").put("room_id", "!elsewhere");
        final var notice = first.deepCopy().put("event_id", "$notice");
        notice.withObject("content").put("msgtype", "m.notice");
        assertThat(RoomService.messages("!room", List.of(first, foreign, first, notice, second)))
                .as("only distinct normal text in this room is retained")
                .containsExactly(first, second);
    }

    /** A missing event id must not let an invalid timeline consume the saved position. */
    @Test
    void aMessageWithoutAnEventIdKeepsThePositionAndFailsProtocol() throws Exception {
        try (FakeHomeserver server = new FakeHomeserver()) {
            this.server = server;
            final RoomService service = service(server);
            queue(server, "start", "[]");
            assertThat(conversation(service, "read").exit())
                    .as("the initial read succeeds")
                    .isZero();
            final Path position;
            try (var files = Files.list(state.resolve("room"))) {
                position =
                        files.filter(path -> path.toString().endsWith(".since"))
                                .findFirst()
                                .orElseThrow();
            }
            final String saved = Files.readString(position);
            server.clearAnswers();
            queue(
                    server,
                    "next",
                    "[{\"type\":\"m.room.message\",\"sender\":\"@matrix:localhost\",\"content\":{\"msgtype\":\"m.text\",\"body\":\"Agent Core: hello\"}}]");
            final Run result = conversation(service, "read");
            assertThat(result.exit())
                    .as("an event without an identity is refused")
                    .isEqualTo(Exit.PROTOCOL);
            assertThat(Files.readString(position))
                    .as("the invalid batch remains unread")
                    .isEqualTo(saved);
        }
    }

    /** Backups must neither refuse nor wait on a person's independent position. */
    @Test
    void aRoomReadAndPostSucceedWhileABackupHoldsTheKeepLock() throws Exception {
        try (FakeHomeserver server = new FakeHomeserver()) {
            this.server = server;
            final RoomService service = service(server);
            Files.createDirectories(state);
            try (FileChannel channel = Keep.lockFile(state);
                    FileLock held = channel.lock()) {
                queue(server, "start", "[]");
                assertThat(conversation(service, "read").exit())
                        .as("a backup cannot refuse the first room read")
                        .isZero();
                server.clearAnswers();
                queue(server, "next", "[]");
                server.answer(200, "{\"event_id\":\"$post\"}");
                final Path file = Files.writeString(dir.resolve("post.txt"), "Agent Matrix: hello");
                assertThat(conversation(service, "post", file.toString()).exit())
                        .as("a backup cannot refuse a room post")
                        .isZero();
                assertThat(server.requests())
                        .as("the post actually reaches the server")
                        .anyMatch(
                                request ->
                                        request.method().equals("PUT")
                                                && request.rawPath()
                                                        .contains("/send/m.room.message/"));
            }
        }
    }

    /** Replacements are not new work and must not block a response. */
    @Test
    void anEditIsSkippedWithoutHoldingAPost() throws Exception {
        try (FakeHomeserver server = new FakeHomeserver()) {
            this.server = server;
            final RoomService service = service(server);
            queue(server, "start", "[]");
            assertThat(conversation(service, "read").exit())
                    .as("the initial read succeeds")
                    .isZero();
            server.clearAnswers();
            queue(
                    server,
                    "next",
                    "[{\"event_id\":\"$edit\",\"type\":\"m.room.message\",\"sender\":\"@matrix:localhost\",\"content\":{\"msgtype\":\"m.text\",\"body\":\"Agent Core: correction\",\"m.relates_to\":{\"rel_type\":\"m.replace\",\"event_id\":\"$old\"}}}]");
            server.answer(200, "{\"event_id\":\"$post\"}");
            final Path file = Files.writeString(dir.resolve("post.txt"), "Agent Matrix: hello");
            assertThat(conversation(service, "post", file.toString()).exit())
                    .as("an edit is not an unread line")
                    .isZero();
        }
    }

    /** Harm guarded: a person's lines that never reached the reader are taken as read. */
    @Test
    void aReadWhoseLinesCannotBeWrittenKeepsThePosition() throws Exception {
        try (FakeHomeserver server = new FakeHomeserver()) {
            this.server = server;
            final RoomService service = service(server);
            queue(server, "start", "[]");
            assertThat(conversation(service, "read").exit())
                    .as("the initial read succeeds")
                    .isZero();
            final Path position;
            try (var files = Files.list(state.resolve("room"))) {
                position =
                        files.filter(path -> path.toString().endsWith(".since"))
                                .findFirst()
                                .orElseThrow();
            }
            final String saved = Files.readString(position);
            server.clearAnswers();
            queue(
                    server,
                    "next",
                    "[{\"event_id\":\"$one\",\"type\":\"m.room.message\",\"sender\":\"@matrix:localhost\",\"content\":{\"msgtype\":\"m.text\",\"body\":\"Agent Core: hello\"}}]");
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            final PrintStream broken =
                    new PrintStream(bytes) {
                        @Override
                        public boolean checkError() {
                            return true;
                        }
                    };

            assertThatThrownBy(
                            () ->
                                    service.run(
                                            request(server, RoomService.Verb.READ, null),
                                            new RoomService.Lines() {
                                                @Override
                                                public void line(final String line) {
                                                    broken.println(line);
                                                }

                                                @Override
                                                public boolean failed() {
                                                    return broken.checkError();
                                                }
                                            }))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> assertThat(failure.exitCode()).isEqualTo(Exit.TEMPORARY));
            assertThat(bytes.toString(StandardCharsets.UTF_8)).contains("Agent Core: hello");
            assertThat(Files.readString(position))
                    .as("the line not written remains unread")
                    .isEqualTo(saved);
        }
    }

    /** Queues the identity, membership, sync and display-name calls for a room command. */
    private static void queue(final FakeHomeserver server, final String next, final String events) {
        server.answer(200, "{\"user_id\":\"@core:localhost\"}")
                .answer(200, "{\"joined_rooms\":[\"!room\"]}")
                .answer(
                        200,
                        "{\"next_batch\":\""
                                + next
                                + "\",\"rooms\":{\"join\":{\"!room\":{\"timeline\":{\"events\":"
                                + events
                                + "}}}}}")
                .answer(
                        200,
                        "{\"joined\":{\"@core:localhost\":{\"display_name\":\"Agent Core\"},\"@matrix:localhost\":{\"display_name\":\"Agent Matrix\"}}}");
    }

    /** Harm guarded: the vault's token, echoed by a homeserver, is printed with its refusal. */
    @Test
    void aRefusalSaysWhatTheHomeserverSaidWithoutTheToken() throws Exception {
        try (FakeHomeserver server = new FakeHomeserver()) {
            server.answer(
                    401, "{\"errcode\":\"M_UNKNOWN_TOKEN\",\"error\":\"no fixture-value known\"}");
            assertThatThrownBy(
                            () ->
                                    service(server)
                                            .run(
                                                    request(server, RoomService.Verb.READ, null),
                                                    new RoomService.Lines() {
                                                        @Override
                                                        public void line(final String line) {}

                                                        @Override
                                                        public boolean failed() {
                                                            return false;
                                                        }
                                                    }))
                    .hasMessageContaining("401 M_UNKNOWN_TOKEN: no *** known");
        }
    }
}
