package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.fuin.porelo.forge.http.Retry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What the client asks again and what it sends once, over both of its ways to the homeserver. */
@Timeout(20)
class RepeatedReadsTest {

    private static final String TOKEN = "syt_test_token_that_must_never_be_printed";

    private static final Ask WHOAMI = Ask.of(MatrixRoutes.WHOAMI);

    /** How the client reaches the homeserver. */
    enum Way {
        TCP,
        SOCKET
    }

    @TempDir private Path dir;

    private FakeHomeserver homeserver;

    private SocketBridge socket;

    private final List<String> told = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void start() throws IOException {
        homeserver = new FakeHomeserver();
        FailedTries.use(told::add);
        socket = new SocketBridge(dir.resolve("hs.sock"), homeserver);
    }

    @AfterEach
    void stop() throws IOException {
        socket.close();
        homeserver.close();
    }

    private MatrixClient client(final Way way) throws Failure {
        return way == Way.TCP
                ? homeserver.client(TOKEN)
                : new MatrixClient(new Config(URI.create("unix:" + dir.resolve("hs.sock")), TOKEN));
    }

    /** Harm guarded: one moment's failure of the homeserver ends a verb. */
    @ParameterizedTest
    @EnumSource
    void aFailedReadIsAskedAgainAndEachFailedTryIsTold(final Way way) throws Exception {
        homeserver
                .answer(503, "{\"errcode\":\"M_UNKNOWN\",\"error\":\"starting " + TOKEN + "\"}")
                .answer(502, "Bad Gateway")
                .answer(200, "{\"user_id\":\"@bob:matrix.test\"}");

        assertThat(client(way).get(WHOAMI).path("user_id").asText()).isEqualTo("@bob:matrix.test");

        assertThat(homeserver.requests()).as("requests that arrived").hasSize(3);
        assertThat(homeserver.waits())
                .as("the waits grow")
                .hasSize(2)
                .satisfies(waits -> assertThat(waits.get(1)).isGreaterThan(waits.get(0)));
        assertThat(told).as("one line a failed try, none for the success").hasSize(2);
        assertThat(told.get(0))
                .matches(
                        "GET /_matrix/client/v3/account/whoami failed at try 1 after \\d+ ms: 503"
                                + " M_UNKNOWN: starting \\*\\*\\*; tried again in \\d+ ms");
        assertThat(told.get(1)).contains(" failed at try 2 after ", " ms: 502 Bad Gateway;");
        assertThat(told.toString()).doesNotContain(TOKEN);
    }

    /** Harm guarded: a homeserver that is down for good is asked without end. */
    @ParameterizedTest
    @EnumSource
    void aReadThatAlwaysFailsEndsAfterFourTries(final Way way) {
        assertThatThrownBy(() -> client(way).get(WHOAMI))
                .isInstanceOfSatisfying(
                        Failure.class, ex -> assertThat(ex.exitCode()).isEqualTo(Exit.TEMPORARY))
                .hasMessageContaining("nothing queued");
        assertThat(homeserver.requests()).hasSize(4);
        assertThat(told).as("the last failure is the verb's own").hasSize(3);
    }

    /**
     * Harm guarded: a lost connection ends a verb, or is asked for without end. Over TCP the JDK's
     * own client asks once more within a try, so there only the tries are counted.
     */
    @ParameterizedTest
    @EnumSource
    void aConnectionLostEachTimeEndsAfterFourTries(final Way way) {
        for (int i = 0; i < 10; i++) {
            homeserver.drop();
        }
        assertThatThrownBy(() -> client(way).get(WHOAMI)).isInstanceOf(Failure.class);
        assertThat(homeserver.waits()).as("waits between four tries").hasSize(3);
        if (way == Way.SOCKET) {
            assertThat(homeserver.requests()).hasSize(4);
        }
    }

    /** Harm guarded: a homeserver that asks for time is pressed further. */
    @ParameterizedTest
    @EnumSource
    void aRateLimitEndsAtOnceAndNamesTheWait(final Way way) {
        homeserver.answer(429, "{\"errcode\":\"M_LIMIT_EXCEEDED\",\"error\":\"slow\"}", 2);
        assertThatThrownBy(() -> client(way).get(WHOAMI))
                .isInstanceOfSatisfying(
                        Failure.class, ex -> assertThat(ex.exitCode()).isEqualTo(Exit.TEMPORARY))
                .hasMessageContaining("to wait 2 s");
        assertThat(homeserver.requests()).hasSize(1);
        assertThat(told).isEmpty();
    }

    /** Harm guarded: a write is done twice, or a sync is held a second time past its caller. */
    @ParameterizedTest
    @EnumSource
    void aWriteAndAHeldSyncAndAPersonsRequestAreSentOnce(final Way way) throws Exception {
        final MatrixClient client = client(way);
        final var body = MatrixClient.JSON.createObjectNode();
        assertThat(client.exchange(RawAsk.post("/_matrix/client/v3/createRoom"), body).status())
                .isEqualTo(500);
        assertThat(homeserver.requests()).as("a write").hasSize(1);
        assertThat(client.exchange(Ask.of(MatrixRoutes.SYNC).heldFor(30_000), null).status())
                .isEqualTo(500);
        assertThat(homeserver.requests()).as("a held sync").hasSize(2);
        assertThat(client.rawExchange(WHOAMI, null).statusCode()).isEqualTo(500);
        assertThat(homeserver.requests()).as("a request for a person").hasSize(3);
        assertThat(client.exchange(Ask.of(MatrixRoutes.SYNC).heldFor(0), null).status())
                .isEqualTo(500);
        assertThat(homeserver.requests()).as("a sync that is not held").hasSize(7);
    }

    /** Harm guarded: a verb takes four times its limit, or shows its token to a stranger again. */
    @Test
    void aTimeLimitAndAForeignListenerAreFinal() {
        assertThat(MatrixClient.again(failed(new HttpTimeoutException("x"))))
                .isEqualTo(Retry.Again.NO);
        assertThat(MatrixClient.again(failed(new SocketWire.ForeignListener("x"))))
                .isEqualTo(Retry.Again.NO);
        assertThat(MatrixClient.again(new Failure(Exit.CONFIG, "x"))).isEqualTo(Retry.Again.NO);
        assertThat(MatrixClient.again(failed(new ConnectException("x"))))
                .isEqualTo(Retry.Again.YES);
    }

    /** Harm guarded: a Retry-After far off holds a verb past the time of one request. */
    @Test
    void aWaitLongerThanTheTimeLeftIsNotWaited() {
        homeserver.answer(503, "{}", 40).answer(503, "{}", 40);
        assertThatThrownBy(() -> client(Way.TCP).get(WHOAMI)).isInstanceOf(Failure.class);
        assertThat(homeserver.waits())
                .as("a second wait would end after the 60 s of one request")
                .containsExactly(Duration.ofSeconds(40));
        assertThat(homeserver.requests()).hasSize(2);
    }

    /** Harm guarded: one moment's failure ends a verb though its write could be done again. */
    @ParameterizedTest
    @EnumSource
    void aWriteThatChangesNothingMoreIsAskedAgain(final Way way) throws Exception {
        homeserver.answer(503, "{}").answer(200, "{\"event_id\":\"$e\"}");
        final Ask send = Ask.of(MatrixRoutes.SEND, "!r", "m.room.message", "t1");
        assertThat(
                        client(way)
                                .put(send, MatrixClient.JSON.createObjectNode().put("body", "x"))
                                .path("event_id")
                                .asText())
                .isEqualTo("$e");
        assertThat(homeserver.requests()).hasSize(2);
        assertThat(homeserver.requests().get(1))
                .as("the same transaction and the same body")
                .isEqualTo(homeserver.requests().get(0));
    }

    private static Failure failed(final IOException cause) {
        return new Failure(Exit.TEMPORARY, "not reachable", cause);
    }
}
