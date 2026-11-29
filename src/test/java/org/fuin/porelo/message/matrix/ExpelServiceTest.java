package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Expelling a login, without the command line: its accounts deactivated, its login kept taken. */
class ExpelServiceTest {

    @TempDir private Path dir;

    private static final Administrator.Retake NO_RETAKE = () -> null;

    private Path home() {
        return dir.resolve("porelo/matrix");
    }

    private static MatrixClient client(final FakeHomeserver homeserver, final String token)
            throws Failure {
        return new MatrixClient(new Config(URI.create(homeserver.url()), token, null, true));
    }

    /** Harm guarded: a request runs as somebody other than the administrator its token names. */
    @Test
    void theRequestsTokenIsTheAdministratorsSession() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"user_id\":\"@porelo:example.org\"}");
            homeserver.answer(200, "{\"joined_rooms\":[\"!admins:example.org\"]}");
            homeserver.answer(200, "{\"alias\":\"#admins:example.org\"}");
            reply(homeserver, users(List.of("@porelo:example.org", "@bob:example.org")));
            reply(homeserver, "The user has been deactivated");
            reply(homeserver, users(List.of("@porelo:example.org")));

            final ExpelService.Answer answer =
                    new ExpelService(client(homeserver, ""), NO_RETAKE, home())
                            .expel(new ExpelService.Request("bob", "the-administrators-token"));

            assertThat(answer)
                    .isEqualTo(new ExpelService.Answer("bob", true, List.of("@bob:example.org")));
            assertThat(homeserver.requests())
                    .as("every request made with the administrator's token")
                    .allSatisfy(
                            request ->
                                    assertThat(request.authorization())
                                            .isEqualTo("Bearer the-administrators-token"));
        }
    }

    /** Harm guarded: the administrator's token reaches a log line through the request's text. */
    @Test
    void theRequestNeverShowsTheToken() {
        assertThat(new ExpelService.Request("bob", "the-administrators-token").toString())
                .contains("bob")
                .doesNotContain("the-administrators-token");
    }

    /**
     * Harm guarded: a purged person stays active, another login is deactivated, or retry expels
     * twice.
     */
    @Test
    void expelDeactivatesOnlyTheLoginAndIsIdempotent() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"joined_rooms\":[\"!admins:example.org\"]}");
            homeserver.answer(200, "{\"alias\":\"#admins:example.org\"}");
            final MatrixClient admin = client(homeserver, "admin-token");
            final AdminRoom room = AdminRoom.of(admin, "@porelo:example.org");
            final List<String> keep =
                    List.of("@porelo:example.org", "@x-bob:example.org", "@t.x-bob:example.org");
            final List<String> all = new java.util.ArrayList<>(keep);
            all.addAll(
                    List.of("@bob:example.org", "@t.bob:example.org", "@porelo.bob:example.org"));
            reply(homeserver, users(all));
            for (int i = 0; i < 3; i++) {
                reply(homeserver, "The user has been deactivated");
            }
            reply(homeserver, users(keep));
            final ExpelService service = new ExpelService(admin, NO_RETAKE, home());
            final ExpelService.Answer first = service.expel("bob", "example.org", room);
            assertThat(first.login()).as("the expelled login is named").isEqualTo("bob");
            assertThat(first.known()).as("the server knew the login").isTrue();
            assertThat(first.expelled())
                    .as("only bob's accounts went, provisioning first")
                    .containsExactly(
                            "@porelo.bob:example.org", "@bob:example.org", "@t.bob:example.org");
            assertThat(
                            homeserver.requests().stream()
                                    .map(FakeHomeserver.Request::body)
                                    .filter(body -> body.contains("!admin users deactivate"))
                                    .toList())
                    .as("the admin-room commands touch only bob's accounts")
                    .hasSize(3)
                    .noneMatch(body -> body.contains("x-bob"));
            reply(homeserver, users(keep));
            final ExpelService.Answer again = service.expel("bob", "example.org", room);
            assertThat(again.known()).as("the record survives deactivation").isTrue();
            assertThat(again.expelled()).as("a repeated expel deactivates nobody").isEmpty();
        }
    }

    static String users(final List<String> ids) {
        return "Found "
                + ids.size()
                + " local user account(s):\n```\n"
                + String.join("\n", ids)
                + "\n```";
    }

    static void reply(final FakeHomeserver homeserver, final String text) {
        homeserver.answer(200, "{\"event_id\":\"$command\"}");
        final var response = MatrixClient.JSON.createObjectNode();
        final var event =
                response.putArray("chunk")
                        .addObject()
                        .put("type", "m.room.message")
                        .put("sender", "@server:example.org")
                        .put("event_id", "$reply");
        final var content = event.putObject("content").put("body", text);
        content.putObject("m.relates_to").putObject("m.in_reply_to").put("event_id", "$command");
        homeserver.answer(200, response.toString());
    }

    /** Harm guarded: expelling bob deactivates another login's task or misses bob's own account. */
    @Test
    void expelSelectsOnlyTheLoginsAccountsWithProvisioningFirst() {
        assertThat(
                        ExpelService.accounts(
                                "bob",
                                "example.org",
                                List.of(
                                        "@bob:example.org",
                                        "@t.x-bob:example.org",
                                        "@task.part.bob:example.org",
                                        "@porelo.bob:example.org",
                                        "@porelo-relay-demo.bob:example.org",
                                        "@porelo.x-bob:example.org",
                                        "@x-bob:example.org",
                                        "@t.bob:elsewhere",
                                        "@porelo:example.org",
                                        "@bobby:example.org")))
                .as("only bob's accounts are deactivated, @porelo.bob before the rest")
                .containsExactly(
                        "@porelo.bob:example.org",
                        "@bob:example.org",
                        "@task.part.bob:example.org",
                        "@porelo-relay-demo.bob:example.org");
    }

    private ExpelService recorder() throws Failure {
        return new ExpelService(
                new MatrixClient(new Config(URI.create("http://127.0.0.1:9"), "", null, true)),
                NO_RETAKE,
                home());
    }

    /** Harm guarded: a mistyped unknown login becomes permanently unavailable. */
    @Test
    void anUnknownLoginIsLeftAvailable() throws Exception {
        assertThat(recorder().record("bob", false)).as("no record or accounts are known").isFalse();
        assertThat(home().resolve("expelled-logins/bob"))
                .as("an unknown login is not marked as expelled")
                .doesNotExist();
    }

    /** Harm guarded: an expelled login can register again or a repeated expel loses its record. */
    @Test
    void anExpelledLoginStaysKnownWithoutARegistrationToken() throws Exception {
        assertThat(recorder().record("bob", true)).as("accounts make the login known").isTrue();
        final Path record = home().resolve("expelled-logins/bob");
        assertThat(record)
                .as("the gate can read the expelled login beside the homeserver data")
                .isRegularFile()
                .isEmptyFile();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(record)))
                .as("only the homeserver's account can read the record")
                .isEqualTo("rw-------");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(record.getParent())))
                .as("only the homeserver's account can enter the records directory")
                .isEqualTo("rwx------");
        assertThat(recorder().record("bob", false)).as("a repeated expel stays known").isTrue();
        assertThat(home().resolve("tokens"))
                .as("expelling a login needs no registration token")
                .doesNotExist();
        assertThat(home().resolve("expelled-logins/x-bob"))
                .as("the longer login stays available")
                .doesNotExist();
    }
}
