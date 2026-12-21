package org.fuin.porelo.message.matrix;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/** A poll with a fake homeserver and isolated inbound and state directories. */
abstract class PollFixture {

    static final String TOKEN = "syt_test_token_that_must_never_be_printed";

    static final String WHOAMI = "{\"user_id\":\"@bob:matrix.test\"}";

    static final String JOINED = "{\"joined_rooms\":[\"!room:matrix.test\"]}";

    @TempDir Path dir;

    FakeHomeserver homeserver;

    Path inbound;

    final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    @BeforeEach
    void setUp() throws IOException {
        homeserver = new FakeHomeserver();
        inbound = Files.createDirectories(dir.resolve("inbound"));
    }

    @AfterEach
    void tearDown() {
        homeserver.close();
    }

    Map<String, String> env() {
        final Map<String, String> env = new HashMap<>();
        env.put(Config.HOMESERVER, homeserver.url());
        env.put(Config.ACCESS_TOKEN, TOKEN);
        env.put("XDG_STATE_HOME", dir.resolve("state").toString());
        return env;
    }

    /** The service as a run of poll would call it, its failure as the exit code it becomes. */
    int poll(final Map<String, String> env, final String... args) {
        try {
            final PollService.Request request = Poll.request(List.of(args), Login.ofALogin(env));
            final List<String> skipped =
                    new PollService(
                                    new MatrixClient(Config.from(env)),
                                    () -> StateDirectory.of(env))
                            .poll(request);
            errBytes.writeBytes(String.join("; ", skipped).getBytes(StandardCharsets.UTF_8));
            return Exit.OK;
        } catch (final Failure failure) {
            errBytes.writeBytes(
                    String.valueOf(failure.getMessage()).getBytes(StandardCharsets.UTF_8));
            return failure.exitCode();
        }
    }

    int poll() {
        return poll(env(), "--into", inbound.toString());
    }

    String stderr() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    long filesIn(final Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.count();
        }
    }

    /** The account's own lock, never the one every poll shares with a backup. */
    static boolean accountLock(final Path file) {
        final String name = file.getFileName().toString();
        return name.endsWith(".lock") && !name.equals(Keep.LOCK);
    }

    static final String SYNC_ROOM = "!room:matrix.test";

    static String message(final String id, final String signature) {
        return """
                {"type":"m.room.message","event_id":"$%s","sender":"@alice:matrix.test",
                 "origin_server_ts":1000,
                 "content":{"msgtype":"m.text","%s":"%s","%s":"%s"}}
                """
                .formatted(
                        id, SendService.MESSAGE_FIELD, id, SendService.SIGNATURE_FIELD, signature);
    }

    static String sync(final String timeline) {
        return """
                {"next_batch":"s2","rooms":{"join":{"%s":{"timeline":%s}}}}
                """
                .formatted(SYNC_ROOM, timeline);
    }

    String name(final String id) {
        return Reference.of("$" + id, 1000) + ".json";
    }
}
