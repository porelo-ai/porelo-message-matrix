package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * What a poll delivers and refuses, against a homeserver that answers what each test needs. What it
 * delivers is proven against the real one in {@code PollIT}.
 */
class PollServiceTest extends PollFixture {

    @Test
    @DisplayName("A token the homeserver refuses is 77, with its reason and never the token")
    void refusedToken() {
        homeserver.answer(401, "{\"errcode\":\"M_UNKNOWN_TOKEN\",\"error\":\"unknown\"}");

        assertThat(poll()).isEqualTo(Exit.NOT_PERMITTED);
        assertThat(stderr()).contains("M_UNKNOWN_TOKEN").doesNotContain(TOKEN);
    }

    @Test
    @DisplayName("An unreachable or failing homeserver is 75, and nothing is written")
    void temporary() throws IOException {
        homeserver.answer(200, WHOAMI).answer(503, "{}");

        assertThat(poll()).isEqualTo(Exit.TEMPORARY);
        assertThat(filesIn(inbound)).isZero();
    }

    @Test
    @DisplayName("A sync without a position to continue from is 76, and no position is saved")
    void syncWithoutNextBatch() throws IOException {
        homeserver.answer(200, WHOAMI).answer(200, JOINED).answer(200, "{\"rooms\":{}}");

        assertThat(poll()).isEqualTo(Exit.PROTOCOL);
        try (Stream<Path> files = Files.list(dir.resolve("state/porelo/transports/matrix"))) {
            assertThat(files.map(f -> f.getFileName().toString()))
                    .noneMatch(name -> name.endsWith(".since"));
        }
    }

    /**
     * Harm guarded: a backup that hangs while it holds the positions would hang every poll of the
     * account, and Porelo would wait on each without end. The backup's lock is held by another
     * process here, as a running backup would hold it.
     */
    @Test
    @DisplayName("While a backup holds the positions, the poll is 75 at once rather than waiting")
    void aBackupHoldsThePositions() throws Exception {
        homeserver.answer(200, WHOAMI).answer(200, JOINED).answer(200, "{\"next_batch\":\"s1\"}");
        assertThat(poll()).as(stderr()).isEqualTo(Exit.OK);
        final Path keepLock = dir.resolve("state/porelo/transports/matrix").resolve(Keep.LOCK);
        assertThat(keepLock).as("the lock every poll shares with a backup").exists();
        homeserver.answer(200, WHOAMI);
        final Process holder =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                LockHolder.class.getName(),
                                keepLock.toString())
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
        try {
            final java.io.BufferedReader said =
                    new java.io.BufferedReader(
                            new java.io.InputStreamReader(
                                    holder.getInputStream(), StandardCharsets.UTF_8));
            assertThat(said.readLine()).as("the other process").isEqualTo("held");

            final int exit = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> poll());
            assertThat(exit).as(stderr()).isEqualTo(Exit.TEMPORARY);
        } finally {
            holder.getOutputStream().close();
            holder.waitFor();
        }
        assertThat(stderr()).contains("a backup is copying the poll positions");
    }

    /**
     * Harm guarded: a new poll must not deliver or advance its position ahead of a waiting backup.
     */
    @Test
    @Timeout(15)
    void aBackupHoldingWantedRefusesThePollAndTheNextPollDelivers() throws Exception {
        final String sync =
                """
                {"next_batch":"s1","rooms":{"join":{"!room:matrix.test":{"timeline":{"events":[
                  {"event_id":"$waiting","origin_server_ts":1000,"sender":"@alice:matrix.test",
                   "type":"m.room.message","content":{"org.fuin.porelo.signature":"c2ln",
                   "org.fuin.porelo.message":"message held for the next poll"}}
                ]}}}}}
                """;
        final Map<String, String> env = env();
        final Path state = Files.createDirectories(StateDirectory.of(env));
        final Path wanted = Files.createFile(state.resolve(Keep.WANTED));
        final Process backup =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                LockHolder.class.getName(),
                                wanted.toString())
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
        try {
            assertThat(backup.inputReader(StandardCharsets.UTF_8).readLine())
                    .as("the backup holds keep.wanted while keep.lock is available")
                    .isEqualTo("held");
            homeserver.answer(200, WHOAMI).answer(200, JOINED).answer(200, sync);

            final int exit =
                    assertTimeoutPreemptively(
                            Duration.ofSeconds(1), () -> poll(env, "--into", inbound.toString()));
            assertThat(exit)
                    .as(
                            "the real poll command must honor the waiting backup's wanted gate: %s",
                            stderr())
                    .isEqualTo(Exit.TEMPORARY);
            assertThat(filesIn(inbound))
                    .as("a refused poll delivers no message or sidecar")
                    .isZero();
            assertThat(
                            state.resolve(
                                    PositionStore.key(Config.from(env), "@bob:matrix.test")
                                            + ".since"))
                    .as("a refused poll must not advance the position")
                    .doesNotExist();
            assertThat(homeserver.requests())
                    .as("a refused poll asks only whose token it has")
                    .extracting(FakeHomeserver.Request::rawPath)
                    .containsExactly("/_matrix/client/v3/account/whoami");
        } finally {
            backup.getOutputStream().close();
            if (!backup.waitFor(5, TimeUnit.SECONDS)) {
                backup.destroyForcibly();
                assertThat(backup.waitFor(5, TimeUnit.SECONDS))
                        .as("the backup lock holder must be reaped")
                        .isTrue();
            }
        }
        homeserver.clearAnswers();
        homeserver.answer(200, WHOAMI).answer(200, JOINED).answer(200, sync);

        assertThat(poll(env, "--into", inbound.toString()))
                .as("the next poll succeeds once the backup has finished: %s", stderr())
                .isEqualTo(Exit.OK);
        final Path message = inbound.resolve(Reference.of("$waiting", 1000) + ".json");
        assertThat(message)
                .as("the refused poll leaves the message available to the next poll")
                .hasContent("message held for the next poll");
        assertThat(Path.of(message + ".sig"))
                .as("the signature arrives with the message")
                .hasContent("sig");
    }

    /**
     * Harm guarded: a conversation relay's poll hands another person's task's text over as a
     * person's, because the mark in its secrets never reaches the check.
     */
    @Test
    void aConversationPollTakesOnlyAPersonsOwnAccountForAPerson() throws IOException {
        homeserver
                .answer(200, "{\"user_id\":\"@porelo-relay-p.alice:matrix.test\"}")
                .answer(200, JOINED)
                .answer(
                        200,
                        """
                        {"next_batch":"s1","rooms":{"join":{"!room:matrix.test":{"timeline":{
                         "limited":false,"events":[
                          {"type":"m.room.message","event_id":"$1","sender":"@t.bob:matrix.test",
                           "origin_server_ts":1790000000000,"content":{"msgtype":"m.text","body":"a"}},
                          {"type":"m.room.message","event_id":"$2","sender":"@carol:matrix.test",
                           "origin_server_ts":1790000000001,"content":{"msgtype":"m.text","body":"b"}}
                        ]}}}}}
                        """);
        final Map<String, String> env = env();
        env.put(Config.LOGIN, "alice");

        assertThat(poll(env, "--into", inbound.toString(), "--persons")).isEqualTo(Exit.OK);

        assertThat(filesIn(inbound)).as("only the person's words are handed over").isEqualTo(1);
        assertThat(stderr()).as("the task's words are named").contains("@t.bob:matrix.test");
    }

    /** Harm guarded: a busy room's cut-short sync loses what it left out, or hands it unordered. */
    @Test
    void aCutShortTimelineFetchesWhatItMissedInOrder() throws Exception {
        homeserver
                .answer(
                        200,
                        "{\"chunk\":[%s,%s],\"end\":\"p2\"}"
                                .formatted(message("c", "AQ=="), message("b", "AQ==")))
                .answer(200, "{\"chunk\":[%s],\"end\":\"p3\"}".formatted(message("a", "AQ==")))
                .answer(200, "{\"chunk\":[],\"end\":\"p3\"}");
        final MatrixClient client =
                new MatrixClient(
                        Config.from(
                                Map.of(
                                        Config.HOMESERVER,
                                        homeserver.url(),
                                        Config.ACCESS_TOKEN,
                                        TOKEN)));
        final var timeline =
                MatrixClient.JSON.readTree(
                        "{\"limited\":true,\"prev_batch\":\"p1\",\"events\":[%s]}"
                                .formatted(message("d", "AQ==")));

        assertThat(PollService.timeline(client, SYNC_ROOM, timeline, "s1"))
                .as("oldest first, the sync's own last")
                .extracting(event -> event.path("event_id").asText())
                .containsExactly("$a", "$b", "$c", "$d");
        assertThat(homeserver.requests())
                .as("paged from where each page ended, down to the last poll's position")
                .extracting(FakeHomeserver.Request::query)
                .satisfiesExactly(
                        first -> assertThat(first).contains("from=p1").contains("to=s1"),
                        second -> assertThat(second).contains("from=p2").contains("to=s1"),
                        third -> assertThat(third).contains("from=p3"));
    }

    /** Harm guarded: a timeline not cut short pays for pages, or repeats what it holds. */
    @Test
    void aWholeTimelineFetchesNothing() throws Exception {
        final MatrixClient client =
                new MatrixClient(
                        Config.from(
                                Map.of(
                                        Config.HOMESERVER,
                                        homeserver.url(),
                                        Config.ACCESS_TOKEN,
                                        TOKEN)));
        final var timeline =
                MatrixClient.JSON.readTree(
                        "{\"limited\":false,\"prev_batch\":\"p1\",\"events\":[%s]}"
                                .formatted(message("d", "AQ==")));

        assertThat(PollService.timeline(client, SYNC_ROOM, timeline, "s1")).hasSize(1);
        assertThat(homeserver.requests()).as("no page asked for").isEmpty();
    }
}
