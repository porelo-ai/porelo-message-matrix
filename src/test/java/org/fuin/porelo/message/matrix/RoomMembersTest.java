package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Which accounts in a conversation's room are a dropped login's, and taking them out. */
class RoomMembersTest {

    private static Map<String, String> members() {
        final Map<String, String> members = new LinkedHashMap<>();
        members.put("@carol:x", "join");
        members.put("@hosta:x", "join");
        members.put("@task.hosta:x", "join");
        members.put("@porelo.hosta:x", "join");
        members.put("@gone.hosta:x", "leave");
        members.put("@porelo-relay-demo.hostb:x", "invite");
        members.put("@porelo.hostc:x", "leave");
        members.put("@porelo.hoste:x", "leave");
        members.put("@porelo-relay-demo.hoste:x", "leave");
        members.put("@t.hoste:x", "join");
        members.put("@job.x-hosta:x", "join");
        members.put("@porelo.x-hosta:x", "leave");
        members.put("@porelo-relay-demo.v2.hostf:x", "join");
        members.put("@porelo.hostd:elsewhere", "join");
        return members;
    }

    /**
     * Harm guarded: a dropped login's tasks stay once its {@code @porelo} left, or dropping one
     * login kicks an account that left already or another login's.
     */
    @Test
    @DisplayName(
            "Dropped logins' accounts in the room are theirs alone, each login's @porelo first")
    void droppedLoginsAccounts() {
        assertThat(
                        RoomMembers.accounts(
                                members(),
                                new TreeSet<>(Set.of("hosta", "hoste")),
                                Set.of("admin", "x-hosta"),
                                "x"))
                .as("the accounts of hosta and hoste, never one the kept x-hosta could claim")
                .containsExactly("@porelo.hosta:x", "@hosta:x", "@task.hosta:x", "@t.hoste:x");
    }

    /**
     * Harm guarded: with {@code hosta} and {@code x-hosta} both dropped, {@code x-hosta}'s task is
     * kicked while its {@code @porelo} is still in to invite it back.
     */
    @Test
    @DisplayName("Every dropped login's @porelo goes before any of their other accounts")
    void everyDroppedPoreloFirst() {
        final Map<String, String> members = new LinkedHashMap<>();
        members.put("@job.x-hosta:x", "join");
        members.put("@porelo.x-hosta:x", "join");
        members.put("@porelo.hosta:x", "join");

        assertThat(
                        RoomMembers.accounts(
                                members,
                                new TreeSet<>(Set.of("hosta", "x-hosta")),
                                Set.of("admin"),
                                "x"))
                .as("both provisioning accounts are removed before the task")
                .containsExactly("@porelo.hosta:x", "@porelo.x-hosta:x", "@job.x-hosta:x");
    }

    /**
     * Harm guarded: a login dropped whose name ends as a kept one's ({@code x-dev} beside {@code
     * dev}) takes the kept login's tasks and relay out, or keeps its own @porelo in the room.
     */
    @Test
    @DisplayName(
            "A kept login's accounts are never touched, and a dropped one's @porelo and relay are its own")
    void aKeptLoginsAccountsAreNeverTouched() {
        final Map<String, String> members = new LinkedHashMap<>();
        members.put("@porelo.x-dev:x", "invite");
        members.put("@porelo-relay-demo.x-dev:x", "join");
        members.put("@t.x-dev:x", "join");

        assertThat(RoomMembers.accounts(members, Set.of("x-dev"), Set.of("dev"), "x"))
                .as("x-dev owns its provisioning account, relay and task")
                .containsExactly("@porelo.x-dev:x", "@porelo-relay-demo.x-dev:x", "@t.x-dev:x");
        assertThat(RoomMembers.accounts(members, Set.of("dev"), Set.of("x-dev"), "x"))
                .as("dropping dev leaves every account of the kept x-dev")
                .isEmpty();
    }

    /**
     * Harm guarded: an account that is let back in as often as it is kicked keeps the verb kicking
     * forever, or the verb ends 0 while the account is still in the room.
     */
    @Test
    @DisplayName("Whoever is still in after the last round is a temporary failure, 75")
    void whoStaysInAfterTheLastRoundIsATemporaryFailure() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final MatrixClient maker =
                    new MatrixClient(new Config(URI.create(homeserver.url()), "token"));
            final Map<String, String> members = new LinkedHashMap<>();
            members.put("@porelo:example.org", "join");
            members.put("@bob:example.org", "join");
            for (int round = 0; round < 5; round++) {
                homeserver.answer(200, "{}").answer(200, membership(members).toString());
            }

            assertThatThrownBy(
                            () ->
                                    RoomMembers.takeOut(
                                            maker,
                                            "!r",
                                            members,
                                            "#porelo-p+c:example.org",
                                            "the login left",
                                            "accounts of bob",
                                            read ->
                                                    RoomMembers.in(
                                                                    read.getOrDefault(
                                                                            "@bob:example.org", ""))
                                                            ? List.of("@bob:example.org")
                                                            : List.of()))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> assertThat(failure.exitCode()).isEqualTo(Exit.TEMPORARY))
                    .hasMessageContaining("after 5 rounds")
                    .hasMessageContaining("@bob:example.org");
            assertThat(homeserver.requests())
                    .as("a kick and a read in each of the five rounds, then nothing")
                    .hasSize(10);
        }
    }

    /** Harm guarded: the account that left by itself is kicked again, or the verb fails on it. */
    @Test
    @DisplayName("Taking out ends once nobody is left in, and names whom it kicked")
    void takingOutEndsOnceNobodyIsIn() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final MatrixClient maker =
                    new MatrixClient(new Config(URI.create(homeserver.url()), "token"));
            final Map<String, String> before = Map.of("@bob:example.org", "join");
            homeserver
                    .answer(200, "{}")
                    .answer(200, membership(Map.of("@bob:example.org", "leave")).toString());

            assertThat(
                            RoomMembers.takeOut(
                                    maker,
                                    "!r",
                                    before,
                                    "#porelo-p+c:example.org",
                                    "the login left",
                                    "accounts of bob",
                                    read ->
                                            RoomMembers.in(
                                                            read.getOrDefault(
                                                                    "@bob:example.org", ""))
                                                    ? List.of("@bob:example.org")
                                                    : List.of()))
                    .containsExactly("@bob:example.org");
            assertThat(homeserver.requests()).as("one kick, one read").hasSize(2);
        }
    }

    private static com.fasterxml.jackson.databind.JsonNode membership(
            final Map<String, String> members) {
        final var answer = MatrixClient.JSON.createObjectNode();
        final var chunk = answer.putArray("chunk");
        members.forEach(
                (id, membership) ->
                        chunk.addObject()
                                .put("state_key", id)
                                .putObject("content")
                                .put("membership", membership));
        return answer;
    }

    /** Harm guarded: an invitation or a kick that took effect ends the verb as failed. */
    @Test
    void aLostInvitationOrKickIsReadFromTheMembership() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(503, "{}").answer(200, "{\"membership\":\"invite\"}");
            RoomMembers.invite(homeserver.client("t"), "!r", "@bob:x");
            homeserver.answer(503, "{}").answer(200, "{\"membership\":\"leave\"}");
            RoomMembers.kick(homeserver.client("t"), "!r", "@bob:x", null);
            assertThat(homeserver.requests()).hasSize(4);

            homeserver.answer(503, "{}").answer(200, "{\"membership\":\"join\"}");
            assertThatThrownBy(() -> RoomMembers.kick(homeserver.client("t"), "!r", "@bob:x", null))
                    .as("one still in was not taken out")
                    .hasMessageContaining("/kick answered 503");
        }
    }
}
