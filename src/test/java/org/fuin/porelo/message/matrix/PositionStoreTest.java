package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Account position persistence and locking through a poll. */
class PositionStoreTest extends PollFixture {

    @Test
    @DisplayName("While another poll for the same account runs, it is 75, so Porelo tries again")
    void anotherPollRuns() throws IOException {
        homeserver.answer(200, WHOAMI).answer(200, JOINED).answer(200, "{\"next_batch\":\"s1\"}");
        assertThat(poll()).as(stderr()).isEqualTo(Exit.OK);
        final Path lockFile;
        try (Stream<Path> files = Files.list(dir.resolve("state/porelo/transports/matrix"))) {
            lockFile = files.filter(PollFixture::accountLock).findFirst().orElseThrow();
        }
        homeserver.answer(200, WHOAMI);

        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
                FileLock held = channel.lock()) {
            assertThat(poll()).isEqualTo(Exit.TEMPORARY);
        }
        assertThat(stderr()).contains("another poll for this account is running");
    }

    /**
     * Harm guarded: two polls of one account at once - two porelod, or a poll started by hand -
     * both write the position, and a message is delivered twice or the position goes back. The lock
     * is held by another process here, as it would be, not by this one.
     */
    @Test
    @DisplayName("While a poll in another process holds the account, it is 75")
    void anotherProcessPolls() throws Exception {
        homeserver.answer(200, WHOAMI).answer(200, JOINED).answer(200, "{\"next_batch\":\"s1\"}");
        assertThat(poll()).as(stderr()).isEqualTo(Exit.OK);
        final Path lockFile;
        try (Stream<Path> files = Files.list(dir.resolve("state/porelo/transports/matrix"))) {
            lockFile = files.filter(PollFixture::accountLock).findFirst().orElseThrow();
        }
        homeserver.answer(200, WHOAMI);
        final Process holder =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                LockHolder.class.getName(),
                                lockFile.toString())
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
        try {
            final java.io.BufferedReader said =
                    new java.io.BufferedReader(
                            new java.io.InputStreamReader(
                                    holder.getInputStream(), StandardCharsets.UTF_8));
            assertThat(said.readLine()).as("the other process").isEqualTo("held");

            assertThat(poll()).as(stderr()).isEqualTo(Exit.TEMPORARY);
        } finally {
            holder.getOutputStream().close();
            holder.waitFor();
        }
        assertThat(stderr()).contains("another poll for this account is running");
    }

    @Test
    @DisplayName("The position is kept under XDG_STATE_HOME, and sent back on the next sync")
    void positionIsKept() {
        homeserver
                .answer(200, WHOAMI)
                .answer(200, JOINED)
                .answer(200, "{\"next_batch\":\"s42\"}")
                .answer(200, WHOAMI)
                .answer(200, JOINED)
                .answer(200, "{\"next_batch\":\"s43\"}");

        assertThat(poll()).as(stderr()).isEqualTo(Exit.OK);
        assertThat(poll()).as(stderr()).isEqualTo(Exit.OK);

        assertThat(homeserver.requests().get(1).rawPath())
                .isEqualTo("/_matrix/client/v3/joined_rooms");
        assertThat(homeserver.requests().get(2).rawPath()).isEqualTo("/_matrix/client/v3/sync");
        assertThat(homeserver.requests())
                .extracting(FakeHomeserver.Request::query)
                .satisfies(
                        queries -> {
                            assertThat(queries.get(2)).doesNotContain("since=");
                            assertThat(queries.get(5)).contains("since=s42");
                        });
    }

    /** Harm guarded: a position from an earlier database is taken, and all since it is lost. */
    @Test
    void aPositionOnlyInRoomsTheAccountLeftIsRefused() throws Exception {
        final Path state = Files.createDirectories(StateDirectory.of(env()));
        final String key = PositionStore.key(Config.from(env()), "@bob:matrix.test");
        Files.writeString(state.resolve(key + ".since"), "s1\n!gone:matrix.test\n");
        homeserver.answer(200, WHOAMI).answer(200, JOINED);

        assertThat(poll()).as(stderr()).isEqualTo(Exit.CONFIG);

        assertThat(stderr()).as("says which file").contains(key + ".since");
    }

    /** Harm guarded: a position in a room still held is refused, and the poll stops for good. */
    @Test
    void aPositionInARoomStillHeldGoesOnAndKeepsTheRooms() throws Exception {
        final Path state = Files.createDirectories(StateDirectory.of(env()));
        final String key = PositionStore.key(Config.from(env()), "@bob:matrix.test");
        Files.writeString(
                state.resolve(key + ".since"), "\ns1\n\n!room:matrix.test\n!gone:matrix.test\n");
        homeserver.answer(200, WHOAMI).answer(200, JOINED).answer(200, "{\"next_batch\":\"s2\"}");

        assertThat(poll()).as(stderr()).isEqualTo(Exit.OK);

        assertThat(homeserver.requests().getLast().query()).as("from it").contains("since=s1");
        assertThat(state.resolve(key + ".since"))
                .as("the new position with the rooms it was taken in")
                .hasContent("s2\n!room:matrix.test");
    }

    /** Harm guarded: another account's position is read, and that account's messages lost. */
    @Test
    void anotherAccountHasAPositionOfItsOwn() throws Failure {
        final Config config = Config.from(env());

        assertThat(PositionStore.key(config, "@bob:matrix.test"))
                .as("the same account, the same file")
                .isEqualTo(PositionStore.key(config, "@bob:matrix.test"))
                .isNotEqualTo(PositionStore.key(config, "@carol:matrix.test"))
                .isNotEmpty();
    }
}
