package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Where {@code read} posts its receipt, and what it refuses. */
class ReadServiceTest {

    private static final String EVENT = "$e1";

    private FakeHomeserver homeserver;

    @BeforeEach
    void setUp() throws IOException {
        homeserver = new FakeHomeserver();
    }

    @AfterEach
    void tearDown() {
        homeserver.close();
    }

    private void read() throws Failure {
        new ReadService(homeserver.client("t")).read(EVENT);
    }

    @Test
    @DisplayName("It posts the read receipt for the event in the room the event says it is in")
    void postsTheReceipt() throws Failure {
        homeserver
                .answer(200, "{\"joined_rooms\":[\"!admins:x\",\"!project\"]}")
                .answer(200, "{\"event_id\":\"$e1\",\"room_id\":\"!project\"}")
                .answer(200, "{\"event_id\":\"$e1\",\"room_id\":\"!project\"}")
                .answer(200, "{}");

        read();

        assertThat(homeserver.requests().getLast())
                .satisfies(
                        request -> {
                            assertThat(request.method()).isEqualTo("POST");
                            assertThat(request.rawPath())
                                    .isEqualTo(
                                            "/_matrix/client/v3/rooms/%21project/receipt/m.read/%24e1");
                        });
    }

    @Test
    @DisplayName("An event no room of the account holds is refused, and nothing is posted")
    void noSuchEvent() {
        homeserver
                .answer(200, "{\"joined_rooms\":[\"!project\"]}")
                .answer(404, "{\"errcode\":\"M_NOT_FOUND\"}");

        assertThatThrownBy(this::read)
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.NOT_PERMITTED));
        assertThat(homeserver.requests())
                .extracting(FakeHomeserver.Request::method)
                .doesNotContain("POST");
    }

    @Test
    @DisplayName("A homeserver that cannot take it now is temporary")
    void temporary() {
        homeserver
                .answer(200, "{\"joined_rooms\":[\"!project\"]}")
                .answer(200, "{\"event_id\":\"$e1\",\"room_id\":\"!project\"}")
                .answer(503, "{}");

        assertThatThrownBy(this::read)
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.TEMPORARY));
    }
}
