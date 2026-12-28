package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** What a conversation's room is left as when another act or a failure comes in between. */
class GateConversationsTest {

    private static final Conversation PLAN = new Conversation("demo", "plan-7");

    private static final GateConversations.Holder HOLDER = () -> {};

    private static void standing(final FakeHomeserver homeserver) {
        homeserver
                .answer(200, "{\"room_id\":\"!r\"}")
                .answer(
                        200,
                        "{\"chunk\":[{\"type\":\"m.room.create\","
                                + "\"sender\":\"@porelo:example.org\"}]}")
                .answer(200, "{\"join_rule\":\"invite\"}")
                .answer(200, "{\"guest_access\":\"forbidden\"}");
    }

    private static String members(final String person, final String porelo) {
        return "{\"chunk\":[{\"state_key\":\"@bob:example.org\",\"content\":{\"membership\":\""
                + person
                + "\"}},{\"state_key\":\"@porelo.bob:example.org\",\"content\":{\"membership\":\""
                + porelo
                + "\"}}]}";
    }

    private static GateConversations as(final FakeHomeserver homeserver, final String login)
            throws Failure {
        return new GateConversations(homeserver.client("admin"), "@porelo:example.org", login);
    }

    /** Harm guarded: a login taken out at that moment is invited back and reads on. */
    @Test
    void aLoginTakenOutWhileItOpensIsNotLetBackIn() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            standing(homeserver);
            homeserver
                    .answer(200, members("join", "leave"))
                    .answer(404, "{\"errcode\":\"M_NOT_FOUND\"}")
                    .answer(200, "{}")
                    .answer(200, members("leave", "invite"))
                    .answer(200, "{}");

            assertThat(as(homeserver, "bob").open(PLAN, HOLDER).state())
                    .as("bob was taken out between the check and the invitation")
                    .isEqualTo(GateConversations.State.REFUSED);

            assertThat(homeserver.requests().getLast().rawPath()).endsWith("/kick");
            assertThat(homeserver.requests().getLast().body())
                    .as("the invitation is taken back")
                    .contains("@porelo.bob:example.org");
        }
    }

    /** Harm guarded: a room said to be ended that everybody in it still writes to. */
    @Test
    void aRoomThatCannotBeSilencedIsNotMarkedEnded() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            standing(homeserver);
            homeserver
                    .answer(200, "{\"users\":{\"@porelo.bob:example.org\":60}}")
                    .answer(200, members("join", "join"))
                    .answer(404, "{\"errcode\":\"M_NOT_FOUND\"}")
                    .answer(503, "{\"errcode\":\"M_UNAVAILABLE\"}");

            assertThatThrownBy(() -> as(homeserver, "bob").close(PLAN))
                    .as("the homeserver fails while the room is silenced")
                    .isInstanceOf(Failure.class);

            assertThat(
                            homeserver.requests().stream()
                                    .filter(request -> request.method().equals("PUT"))
                                    .map(FakeHomeserver.Request::rawPath)
                                    .toList())
                    .as("no mark that it ended")
                    .isNotEqualTo(List.of())
                    .noneMatch(path -> path.contains(Conversation.CLOSED));
        }
    }

    /** Harm guarded: the relay's account of an ended conversation still signs in. */
    @Test
    void aRelayPutOutByARunCutShortStillLosesItsAccount() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            standing(homeserver);
            homeserver
                    .answer(200, "{\"users\":{\"@porelo.bob:example.org\":60}}")
                    .answer(
                            200,
                            "{\"chunk\":[{\"state_key\":\"@porelo-relay-demo+plan-7.bob:example.org\","
                                    + "\"content\":{\"membership\":\"leave\"}}]}")
                    .answer(200, "{}")
                    .answer(200, "{}")
                    .answer(200, "{}");

            assertThat(as(homeserver, "bob").close(PLAN).state())
                    .as("the second run finishes")
                    .isEqualTo(GateConversations.State.CLOSED);

            assertThat(homeserver.requests().getLast().rawPath())
                    .as("the account is deactivated")
                    .startsWith("/_synapse/admin/v2/users/");
        }
    }

    /** Harm guarded: the feature, and the room with it, taken out while nothing holds it. */
    @Test
    void theHolderHoldsAgainOnceTheRoomStands() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(404, "{\"errcode\":\"M_NOT_FOUND\"}")
                    .answer(200, "{\"room_id\":\"!r\"}");
            final List<Integer> asked = new java.util.ArrayList<>();

            as(homeserver, "bob").open(PLAN, () -> asked.add(homeserver.requests().size()));

            assertThat(asked)
                    .as("held before the room is made, and again after, since a count lets go")
                    .containsExactly(1, 2);
        }
    }

    /** Harm guarded: an ended conversation's relay stays usable since a task slipped in. */
    @Test
    void aCloseCutShortIsFinishedThoughATaskIsIn() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            standing(homeserver);
            homeserver
                    .answer(200, "{\"users\":{\"@porelo.bob:example.org\":60}}")
                    .answer(
                            200,
                            "{\"chunk\":[{\"state_key\":\"@porelo-demo-worker.bob:example.org\","
                                    + "\"content\":{\"membership\":\"join\"}}]}")
                    .answer(200, "{}")
                    .answer(200, "{}");

            assertThat(as(homeserver, "bob").close(PLAN).state())
                    .as("marked ended already")
                    .isEqualTo(GateConversations.State.CLOSED);
        }
    }

    /** Harm guarded: a second room for one conversation, each with a part of its people. */
    @Test
    void aRoomWhoseMakingWasNotAnsweredIsTakenByItsAlias() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(404, "{\"errcode\":\"M_NOT_FOUND\"}").answer(503, "{}");
            standing(homeserver);
            homeserver
                    .answer(200, members("invite", "invite"))
                    .answer(404, "{\"errcode\":\"M_NOT_FOUND\"}")
                    .answer(200, "{\"users\":{\"@porelo.bob:example.org\":60}}");

            assertThat(as(homeserver, "bob").open(PLAN, HOLDER))
                    .isEqualTo(new GateConversations.Outcome(GateConversations.State.OPEN, "!r"));

            assertThat(homeserver.requests())
                    .filteredOn(request -> request.rawPath().endsWith("/createRoom"))
                    .hasSize(1);
        }
    }

    /** Harm guarded: a room under the alias that this gate did not make is taken for its own. */
    @Test
    void aRoomSomebodyElseMadeIsNotTakenAfterALostAnswer() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(404, "{\"errcode\":\"M_NOT_FOUND\"}")
                    .answer(503, "{}")
                    .answer(200, "{\"room_id\":\"!r\"}")
                    .answer(
                            200,
                            "{\"chunk\":[{\"type\":\"m.room.create\","
                                    + "\"sender\":\"@eve:example.org\"}]}")
                    .answer(200, "{\"join_rule\":\"invite\"}")
                    .answer(200, "{\"guest_access\":\"forbidden\"}");

            assertThatThrownBy(() -> as(homeserver, "bob").open(PLAN, HOLDER))
                    .isInstanceOf(Failure.class);
        }
    }

    /** Harm guarded: a login reads a conversation another one made in the same moment. */
    @Test
    void aRoomAnotherLoginMadeMeanwhileIsNotOpenedAfterALostAnswer() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(404, "{\"errcode\":\"M_NOT_FOUND\"}").answer(503, "{}");
            standing(homeserver);
            homeserver.answer(200, members("join", "join"));

            assertThat(as(homeserver, "carol").open(PLAN, HOLDER).state())
                    .isEqualTo(GateConversations.State.REFUSED);
        }
    }
}
