package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeping and dropping a project's room as the homeserver's administrator, without the command
 * line.
 */
class KeepRoomServiceTest {

    @TempDir private Path dir;

    private static final Administrator.Retake NO_RETAKE = () -> null;

    private static MatrixClient client(final FakeHomeserver homeserver, final String token)
            throws Failure {
        return new MatrixClient(new Config(URI.create(homeserver.url()), token, null, true));
    }

    private KeepRoomService service(final FakeHomeserver homeserver) throws Failure {
        return new KeepRoomService(client(homeserver, ""), NO_RETAKE, dir);
    }

    /** Harm guarded: a room is kept or dropped with a token that is not the administrator's. */
    @Test
    void aTokenOfAnotherAccountIsRefusedBeforeTheRoomIsLookedAt() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"user_id\":\"@bob:example.org\"}");

            assertThatThrownBy(
                            () ->
                                    service(homeserver)
                                            .drop(
                                                    new KeepRoomService.DropRequest(
                                                            "demo", "bobs-token")))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG))
                    .hasMessageContaining("not the homeserver administrator's");
            assertThat(homeserver.requests()).as("only whose the token is").hasSize(1);
        }
    }

    /** Harm guarded: dropping a room that is not there fails, so the helper retries for good. */
    @Test
    void droppingARoomThatIsNotThereChangesNothing() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"user_id\":\"@porelo:example.org\"}");
            homeserver.answer(404, "{\"errcode\":\"M_NOT_FOUND\",\"error\":\"no such alias\"}");

            final KeepRoomService.Dropped dropped =
                    service(homeserver)
                            .drop(
                                    new KeepRoomService.DropRequest(
                                            "demo", "the-administrators-token"));

            assertThat(dropped)
                    .isEqualTo(
                            new KeepRoomService.Dropped(
                                    ProjectRoom.alias("demo", "example.org"), false, List.of()));
            assertThat(homeserver.requests())
                    .as("every request made with the administrator's token")
                    .allSatisfy(
                            request ->
                                    assertThat(request.authorization())
                                            .isEqualTo("Bearer the-administrators-token"));
        }
    }

    /** Harm guarded: the administrator's token reaches a log line through a request's text. */
    @Test
    void theRequestsNeverShowTheToken() {
        assertThat(
                        new KeepRoomService.KeepRequest(
                                        "demo",
                                        List.of("ada"),
                                        List.of(new KeepRoomService.DisplayName("ada", "Ada")),
                                        "the-administrators-token")
                                .toString())
                .contains("demo")
                .doesNotContain("the-administrators-token");
        assertThat(new KeepRoomService.DropRequest("demo", "the-administrators-token").toString())
                .contains("demo")
                .doesNotContain("the-administrators-token");
    }

    /**
     * Harm guarded: a large room is kept by one call to the homeserver that grows with it, or some
     * of its persons are left uninvited.
     */
    @Test
    void aRoomOfMoreThanFiveHundredIsKeptOneInvitationAtATime() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final MatrixClient admin = client(homeserver, "token");
            homeserver.answer(200, membership(Map.of("@porelo:example.org", "join")).toString());
            final List<String> logins =
                    java.util.stream.IntStream.rangeClosed(1, 501)
                            .mapToObj(i -> "host" + i)
                            .toList();
            for (int i = 0; i < 2 * logins.size(); i++) {
                homeserver.answer(200, "{}");
            }

            final var answer =
                    KeepRoomService.keepTo(
                            admin, "!r", "#porelo-p:example.org", "example.org", logins);

            assertThat(answer.invited())
                    .as("both accounts of every one of the 501 logins, each once")
                    .containsExactlyInAnyOrderElementsOf(
                            logins.stream()
                                    .flatMap(
                                            l ->
                                                    java.util.stream.Stream.of(
                                                            "@" + l + ":example.org",
                                                            "@porelo." + l + ":example.org"))
                                    .toList());
            final var invitations =
                    homeserver.requests().stream()
                            .filter(r -> r.rawPath().endsWith("/invite"))
                            .toList();
            assertThat(invitations)
                    .as("one invitation per account, each naming one account")
                    .hasSize(2 * logins.size())
                    .allSatisfy(
                            r ->
                                    assertThat(MatrixClient.JSON.readTree(r.body()).size())
                                            .isEqualTo(1));
            assertThat(homeserver.requests().stream().filter(r -> r.rawPath().endsWith("/members")))
                    .as("the members are read once")
                    .hasSize(1);
        }
    }

    /**
     * Harm guarded: the same list changes the room, or dropping a login takes out the administrator
     * or a kept login's account.
     */
    @Test
    void theListInvitesTheMissingAndDropsOnlyWhoItNoLongerNames() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final MatrixClient admin = client(homeserver, "token");
            final Map<String, String> members = new LinkedHashMap<>();
            members.put("@porelo:example.org", "join");
            members.put("@bob:example.org", "join");
            members.put("@porelo.bob:example.org", "invite");
            members.put("@task.part.bob:example.org", "join");
            members.put("@t.x-bob:example.org", "join");
            homeserver.answer(200, membership(members).toString());
            for (int i = 0; i < 2; i++) {
                homeserver.answer(200, "{}");
            }
            for (final String kicked : List.of("@porelo.bob", "@bob", "@task.part.bob")) {
                members.put(kicked + ":example.org", "leave");
                homeserver.answer(200, "{}");
            }
            homeserver.answer(200, membership(members).toString());

            final var answer =
                    KeepRoomService.keepTo(
                            admin, "!r", "#porelo-p:example.org", "example.org", List.of("x-bob"));

            assertThat(answer.invited())
                    .as("the kept login's two accounts")
                    .containsExactly("@x-bob:example.org", "@porelo.x-bob:example.org");
            assertThat(answer.removed())
                    .as("bob alone, provisioning first; neither the administrator nor x-bob's")
                    .containsExactly(
                            "@porelo.bob:example.org",
                            "@bob:example.org",
                            "@task.part.bob:example.org");
        }
    }

    /** Harm guarded: someone who cannot be taken out keeps the helper in a loop for good. */
    @Test
    void whoStaysInAfterTheLastRoundIsATemporaryFailure() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final MatrixClient admin = client(homeserver, "token");
            final Map<String, String> members = new LinkedHashMap<>();
            members.put("@porelo:example.org", "join");
            members.put("@bob:example.org", "join");
            homeserver.answer(200, membership(members).toString());
            for (int round = 0; round < 5; round++) {
                homeserver.answer(200, "{}").answer(200, membership(members).toString());
            }

            assertThatThrownBy(
                            () ->
                                    KeepRoomService.keepTo(
                                            admin,
                                            "!r",
                                            "#porelo-p:example.org",
                                            "example.org",
                                            List.of()))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> assertThat(failure.exitCode()).isEqualTo(Exit.TEMPORARY))
                    .hasMessageContaining("after 5 rounds");
        }
    }

    /**
     * Harm guarded: an account is named on a run refused for a ban, or named after its invitation
     * went out, so the invitation shows the Matrix id.
     */
    @Test
    void aNameIsGivenAfterTheBanCheckAndBeforeTheInvitation(@TempDir final Path home)
            throws Exception {
        Files.createDirectories(home.resolve("gate"));
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final MatrixClient admin = client(homeserver, "token");
            homeserver.answer(200, membership(Map.of("@ada:example.org", "ban")).toString());

            assertThatThrownBy(
                            () ->
                                    KeepRoomService.keepTo(
                                            admin,
                                            "!r",
                                            "#porelo-p:example.org",
                                            "example.org",
                                            List.of("ada"),
                                            Map.of("ada", "Ada"),
                                            home))
                    .as("a banned login")
                    .isInstanceOf(Failure.class);
            assertThat(homeserver.requests())
                    .as("nothing named on a refused run")
                    .noneMatch(r -> r.rawPath().contains("/_synapse/"));

            homeserver.clearAnswers();
            homeserver
                    .answer(200, membership(Map.of()).toString())
                    .answer(200, "{\"available\":true}")
                    .answer(200, "{}")
                    .answer(200, "{}")
                    .answer(200, "{}")
                    .answer(200, membership(Map.of()).toString());
            KeepRoomService.keepTo(
                    admin,
                    "!r",
                    "#porelo-p:example.org",
                    "example.org",
                    List.of("ada"),
                    Map.of("ada", "Ada"),
                    home);

            final List<String> writes =
                    homeserver.requests().stream()
                            .filter(r -> !r.method().equals("GET"))
                            .map(r -> r.method() + " " + r.rawPath())
                            .toList();
            assertThat(writes)
                    .as("made with the name first, then both invitations")
                    .startsWith(
                            "PUT /_synapse/admin/v2/users/%40ada%3Aexample.org",
                            "POST /_matrix/client/v3/rooms/%21r/invite");
        }
    }

    static com.fasterxml.jackson.databind.JsonNode membership(final Map<String, String> members) {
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
}
