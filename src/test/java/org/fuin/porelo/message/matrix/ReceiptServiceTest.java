package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** What {@code receipt} finds became of a message, as the account it was for sees it. */
class ReceiptServiceTest {

    private static final String PROJECT = "!project";

    private static final String OTHER = "!admins:matrix.test";

    private static final String EVENT = "$e1";

    private static final String BOB = "@bob:matrix.test";

    private FakeHomeserver homeserver;

    @BeforeEach
    void setUp() throws IOException {
        homeserver = new FakeHomeserver();
    }

    @AfterEach
    void tearDown() {
        homeserver.close();
    }

    private ReceiptService.Answer receipt() throws Failure {
        return new ReceiptService(homeserver.client("t"))
                .state(new ReceiptService.Request(EVENT, BOB));
    }

    private static String event() {
        return "{\"event_id\":\""
                + EVENT
                + "\",\"room_id\":\""
                + PROJECT
                + "\",\"type\":\"m.room.message\"}";
    }

    @Test
    @DisplayName(
            "An event a homeserver answers under the wrong room is looked for in its own room, as its room_id says")
    void trustsTheEventsOwnRoom() throws Failure {
        homeserver
                .answer(200, "{\"joined_rooms\":[\"" + OTHER + "\",\"" + PROJECT + "\"]}")
                // Asked under the admin room, the event comes back anyway - naming the room it is
                // really in.
                .answer(200, event())
                .answer(200, event())
                .answer(200, "{\"next_batch\":\"s1\",\"rooms\":{\"join\":{}}}")
                .answer(200, "{\"membership\":\"join\"}");

        assertThat(receipt()).isEqualTo(new ReceiptService.Answer("delivered", null, null));
        assertThat(homeserver.requests().getLast().rawPath())
                .isEqualTo(
                        "/_matrix/client/v3/rooms/%21project/state/m.room.member/%40bob%3Amatrix.test");
    }

    /**
     * Harm guarded: a receipt in a thread says nothing of the room's main timeline, where Porelo's
     * messages are; taken as read, a task stops waiting on a person who never read its message.
     */
    @Test
    @DisplayName("A receipt in a thread does not make a message read")
    void receiptInAThreadIsNotRead() throws Failure {
        homeserver
                .answer(200, "{\"joined_rooms\":[\"" + PROJECT + "\"]}")
                .answer(200, event())
                .answer(
                        200,
                        "{\"next_batch\":\"s1\",\"rooms\":{\"join\":{\""
                                + PROJECT
                                + "\":{\"ephemeral\":{\"events\":[{\"type\":\"m.receipt\",\"content\":"
                                + "{\""
                                + EVENT
                                + "\":{\"m.read\":{\"@bob:matrix.test\":{\"ts\":1790000000000,"
                                + "\"thread_id\":\"$root\"}}}}}]}}}}}")
                .answer(200, "{\"membership\":\"join\"}");

        assertThat(receipt().state()).isEqualTo("delivered");
    }

    @Test
    @DisplayName("A read receipt on the event itself is read, with its time")
    void readWithItsTime() throws Failure {
        homeserver
                .answer(200, "{\"joined_rooms\":[\"" + PROJECT + "\"]}")
                .answer(200, event())
                .answer(
                        200,
                        "{\"next_batch\":\"s1\",\"rooms\":{\"join\":{\""
                                + PROJECT
                                + "\":{\"ephemeral\":{\"events\":[{\"type\":\"m.receipt\",\"content\":"
                                + "{\""
                                + EVENT
                                + "\":{\"m.read\":{\"@bob:matrix.test\":{\"ts\":1790000000000}}}}}]}}}}}");

        assertThat(receipt())
                .isEqualTo(new ReceiptService.Answer("read", 1_790_000_000_000L, null));
    }

    @Test
    @DisplayName("An event no room holds is an answer that cannot say, not a failure")
    void noRoomCannotSay() throws Failure {
        homeserver.answer(200, "{\"joined_rooms\":[]}");

        assertThat(receipt())
                .isEqualTo(
                        new ReceiptService.Answer(
                                "unknown", null, "no room this account is in holds " + EVENT));
    }
}
