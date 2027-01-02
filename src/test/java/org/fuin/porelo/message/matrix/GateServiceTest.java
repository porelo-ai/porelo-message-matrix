package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Who may sign in, register or open a room, and what is passed to the homeserver: the gate's use
 * cases, each request handed to the service as a record, with no socket.
 */
class GateServiceTest {
    @TempDir private Path dir;
    private final Map<String, String> env = new HashMap<>();
    private final List<String> calls = new ArrayList<>();
    private Path group;
    private String identity = "@alice:example.org";
    private GateService service;
    private final String adminToken = Accounts.secret();
    private final String sessionToken = Accounts.secret();
    private boolean taken;
    private int identityStatus = 200;
    private static final String ADMIN_DETAIL = "database at 192.0.2.7 refused";
    private static final String INTERNAL_ADDRESS = "https://internal.example.org";

    private int createStatus = 200;
    private int adminLoginStatus = 200;
    private int loginStatus = 200;
    private int availabilityStatus = 200;
    private boolean answeredNotAvailable;
    private boolean takenAtSecondAsk;
    private int asked;
    private String lastAnswer = "";
    private String lastReason = "";

    /** What the person's account data was set to through the gate, by path, with whose token. */
    private final Map<String, String> accountData = new java.util.LinkedHashMap<>();

    private final List<String> accountDataTokens = new ArrayList<>();
    private int accountDataStatus = 200;
    private boolean accountDataUnreachable;
    private int logoutStatus = 200;

    /** As a real administrator's API words a failure: what the caller must not read. */
    private static GateResponse adminFailure(final int status) {
        final byte[] body =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("errcode", "M_UNKNOWN")
                        .put("error", ADMIN_DETAIL)
                        .toString()
                        .getBytes(StandardCharsets.UTF_8);
        return GateResponse.upstream(
                new Wire.Reply(status, body), status + " M_UNKNOWN: " + ADMIN_DETAIL);
    }

    @BeforeEach
    void prepare() throws Exception {
        behind = new FakeHomeserver();
        env.put("XDG_CONFIG_HOME", dir.resolve("config").toString());
        group = Files.writeString(dir.resolve("group"), "porelo-people:x:101:alice\n");
        GateFiles.privateDirectory(GateFiles.directory(env));
        GateFiles.write(GateFiles.directory(env).resolve("admin-token"), adminToken, false);
        Files.writeString(
                HomeserverConf.directory(env).resolve("homeserver.conf"),
                "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8009\n");
        service =
                new GateService(
                        "alice",
                        HomeserverConf.directory(env),
                        group,
                        new GateService.Backend() {
                            @Override
                            public GateResponse exchange(
                                    final String token,
                                    final Ask ask,
                                    final @Nullable JsonNode body)
                                    throws IOException {
                                return answer(token, ask.route().method(), address(ask), body);
                            }

                            @Override
                            public GateResponse passwordLogin(final GateRequest request)
                                    throws IOException {
                                return answer("", request.method(), request.path(), null);
                            }

                            private GateResponse answer(
                                    final String token,
                                    final String method,
                                    final String path,
                                    final @Nullable JsonNode body)
                                    throws IOException {
                                calls.add(path);
                                if (path.endsWith("/v3/logout") && logoutStatus != 200) {
                                    return GateResponse.error(logoutStatus, "M_UNKNOWN");
                                }
                                if (method.equals("PUT") && path.contains("/account_data/")) {
                                    if (accountDataUnreachable) {
                                        throw new IOException("the homeserver went away");
                                    }
                                    if (accountDataStatus != 200) {
                                        return GateResponse.error(
                                                accountDataStatus, "M_LIMIT_EXCEEDED");
                                    }
                                    accountData.put(path, String.valueOf(body));
                                    accountDataTokens.add(token);
                                    return new GateResponse(
                                            200, MatrixClient.JSON.createObjectNode());
                                }
                                if (path.endsWith("whoami")) {
                                    return new GateResponse(
                                            token.equals(adminToken) ? 200 : identityStatus,
                                            MatrixClient.JSON
                                                    .createObjectNode()
                                                    .put(
                                                            "user_id",
                                                            token.equals(adminToken)
                                                                    ? "@porelo:example.org"
                                                                    : identity)
                                                    .put("device_id", "device"));
                                }
                                if (path.contains("username_available")) {
                                    asked++;
                                    if (taken || takenAtSecondAsk && asked > 1) {
                                        return GateResponse.error(400, "M_USER_IN_USE");
                                    }
                                    if (availabilityStatus != 200) {
                                        return adminFailure(availabilityStatus);
                                    }
                                    return new GateResponse(
                                            200,
                                            MatrixClient.JSON
                                                    .createObjectNode()
                                                    .put("available", !answeredNotAvailable));
                                }
                                if (path.startsWith("/_synapse/admin/v2/users/")) {
                                    return createStatus == 200 || createStatus == 201
                                            ? new GateResponse(
                                                    createStatus,
                                                    MatrixClient.JSON.createObjectNode())
                                            : adminFailure(createStatus);
                                }
                                if (path.startsWith("/_synapse/")
                                        && path.endsWith("/login")
                                        && adminLoginStatus != 200) {
                                    return adminFailure(adminLoginStatus);
                                }
                                if (path.endsWith("/v3/login") && loginStatus != 200) {
                                    return GateResponse.error(loginStatus, "M_FORBIDDEN");
                                }
                                if (path.startsWith("/_synapse/") && path.endsWith("/login")) {
                                    return new GateResponse(
                                            200,
                                            MatrixClient.JSON
                                                    .createObjectNode()
                                                    .put("access_token", sessionToken));
                                }
                                if (path.endsWith("/login")) {
                                    return new GateResponse(
                                            200,
                                            MatrixClient.JSON
                                                    .createObjectNode()
                                                    .put("user_id", identity)
                                                    .put("access_token", Accounts.secret())
                                                    .put("device_id", "device")
                                                    .put("well_known", INTERNAL_ADDRESS));
                                }
                                return new GateResponse(
                                        200,
                                        MatrixClient.JSON
                                                .createObjectNode()
                                                .put("available", true));
                            }

                            @Override
                            public GateService.Passed forward(
                                    final GateRequest request, final OutputStream out)
                                    throws IOException {
                                calls.add(request.path());
                                new GateResponse(200, MatrixClient.JSON.createObjectNode())
                                        .write(out, false);
                                return new GateService.Passed(200, "");
                            }

                            @Override
                            public MatrixClient client(final String token) throws Failure {
                                return new MatrixClient(
                                        new Config(java.net.URI.create(behind.url()), token));
                            }

                            @Override
                            public void hold() {
                                calls.add("hold");
                            }
                        },
                        new GateLoginTokens(
                                GateFiles.directory(env).resolve("login-tokens"),
                                java.time.Clock.systemUTC()));
    }

    /** Harm guarded: a task's token or a client's session makes or ends a conversation. */
    @Test
    void onlyThePorelosOwnAccountOpensOrClosesAConversation() throws Exception {
        for (final String other :
                java.util.List.of(
                        "@alice:example.org",
                        "@porelo-demo-worker.alice:example.org",
                        "@porelo-relay-demo+plan-7.alice:example.org")) {
            identity = other;
            for (final String verb : java.util.List.of("open", "close")) {
                assertThat(
                                request(
                                        "POST",
                                        GateService.CONVERSATION + verb,
                                        sessionToken,
                                        CONVERSATION))
                        .as("%s by %s", verb, other)
                        .isEqualTo(403);
            }
        }
        assertThat(behind.requests()).as("nothing done as the administrator").isEmpty();
    }

    /** Harm guarded: a room stands that nothing holds, or the caller names whom it lets in. */
    @Test
    void aConversationIsHeldFirstAndInvitesOnlyTheCaller() throws Exception {
        identity = "@porelo.alice:example.org";
        behind.answer(404, "{\"errcode\":\"M_NOT_FOUND\"}").answer(200, "{\"room_id\":\"!r\"}");

        assertThat(
                        request(
                                "POST",
                                GateService.CONVERSATION + "open",
                                sessionToken,
                                "{\"project\":\"demo\",\"conversation\":\"plan-7\","
                                        + "\"invite\":[\"@bob:example.org\"],\"login\":\"bob\"}"))
                .as("the conversation opened")
                .isEqualTo(200);

        assertThat(calls).as("the holder holds").contains("hold");
        final JsonNode made = MatrixClient.JSON.readTree(behind.requests().getLast().body());
        assertThat(made.path("invite"))
                .as("who is let in")
                .extracting(JsonNode::asText)
                .containsExactly("@porelo.alice:example.org", "@alice:example.org");
    }

    private void behindStandsARoomMadeBy(final String creator) {
        behind.answer(200, "{\"room_id\":\"!r\"}")
                .answer(
                        200,
                        "{\"creator\":\""
                                + creator
                                + "\",\"join_rules\":\"invite\",\"guest_access\":\"forbidden\"}");
    }

    /** Harm guarded: a lasting refusal reads as a gate in trouble, and is tried for ever. */
    @Test
    void aForeignRoomIsAnswered403WithItsMakerNotA502() throws Exception {
        identity = "@porelo.alice:example.org";
        behindStandsARoomMadeBy("@bob:example.org");

        assertThat(request("POST", GateService.CONVERSATION + "open", sessionToken, CONVERSATION))
                .as("the conversation opened over a foreign room: %s", lastAnswer)
                .isEqualTo(403);
        assertThat(lastAnswer)
                .contains("\"ORG.FUIN.PORELO.FOREIGN_ROOM\"")
                .contains("@bob:example.org");
    }

    /** Harm guarded: a homeserver that echoes a token puts it into a login's hands or the log. */
    @Test
    void aForeignRoomsRefusalNeverCarriesAToken() throws Exception {
        identity = "@porelo.alice:example.org";
        for (final String token : java.util.List.of(adminToken, sessionToken)) {
            behindStandsARoomMadeBy("@" + token + ":example.org");

            request("POST", GateService.CONVERSATION + "open", sessionToken, CONVERSATION);

            assertThat(lastAnswer).contains("FOREIGN_ROOM").contains("***");
            assertThat(lastAnswer.contains(token)).as("the token is in the answer").isFalse();
            assertThat(lastReason.contains(token)).as("the token is in the log").isFalse();
        }
    }

    /** Harm guarded: a login learns whose conversation it is refused. */
    @Test
    void anotherLoginsConversationIsRefusedNamingNobody() throws Exception {
        identity = "@porelo.alice:example.org";
        behindStandsARoomMadeBy("@porelo:example.org");
        behind.answer(
                200,
                "{\"chunk\":[{\"state_key\":\"@bob:example.org\","
                        + "\"content\":{\"membership\":\"join\"}}]}");

        assertThat(request("POST", GateService.CONVERSATION + "open", sessionToken, CONVERSATION))
                .isEqualTo(403);
        assertThat(lastAnswer).contains("\"M_FORBIDDEN\"").doesNotContain("@", "!r");
    }

    /** Harm guarded: a name that is no conversation's reaches the administrator's requests. */
    @Test
    void aNameOfAnotherShapeIsRefusedBeforeAnything() throws Exception {
        identity = "@porelo.alice:example.org";
        for (final String name : java.util.List.of("", "a+b", "a/b", "Plan", "a:b", "7x")) {
            assertThat(
                            request(
                                    "POST",
                                    GateService.CONVERSATION + "open",
                                    sessionToken,
                                    "{\"project\":\"demo\",\"conversation\":\"" + name + "\"}"))
                    .as("the conversation '%s'", name)
                    .isEqualTo(400);
        }
        assertThat(request("POST", GateService.CONVERSATION + "drop", sessionToken, CONVERSATION))
                .as("a verb the gate does not have is not forwarded")
                .isEqualTo(404);
        assertThat(behind.requests()).isEmpty();
    }

    private static final String CONVERSATION = "{\"project\":\"demo\",\"conversation\":\"plan-7\"}";

    /** The homeserver as the administrator's client reaches it. */
    private FakeHomeserver behind;

    @org.junit.jupiter.api.AfterEach
    void stop() {
        behind.close();
    }

    private int request(
            final String method, final String path, final String token, final String body)
            throws Exception {
        return request(method, path, token, body, "localhost");
    }

    private int request(
            final String method,
            final String path,
            final String token,
            final String body,
            final String host)
            throws Exception {
        return request(method, path, token, body, host, "");
    }

    /**
     * The service's answer to one request, its status returned and its text, the gate's own or the
     * homeserver's as passed, kept in {@link #lastAnswer}.
     */
    private int request(
            final String method,
            final String path,
            final String token,
            final String body,
            final String host,
            final String headers)
            throws Exception {
        final GateService.Answer answer =
                service.answer(record(method, path, token, body, host, headers));
        final var out = new ByteArrayOutputStream();
        final int status =
                switch (answer) {
                    case GateService.Answer.Own own -> {
                        own.response().write(out, false);
                        lastReason = own.response().reason();
                        yield own.response().status();
                    }
                    case GateService.Answer.Forwarded forwarded ->
                            forwarded.copy().to(out).status();
                };
        lastAnswer = out.toString(StandardCharsets.UTF_8);
        return status;
    }

    /** Harm guarded: the gate decides on one request and forwards another. */
    @Test
    @DisplayName("A request whose parts differ from the request read cannot be made")
    void aRequestIsWhatWasRead() throws IOException {
        final GateService.Request read =
                record("GET", "/_matrix/client/v3/account/whoami", "tok", "", "gate.localhost", "");
        assertThatThrownBy(
                        () ->
                                new GateService.Request(
                                        read.method(),
                                        "/_matrix/client/versions",
                                        read.host(),
                                        read.origin(),
                                        read.fetchSite(),
                                        read.token(),
                                        read.username(),
                                        read.redirectUrl(),
                                        read.body(),
                                        read.wire()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** The record of a request as a client sends it, with the request itself to forward. */
    private static GateService.Request record(
            final String method,
            final String path,
            final String token,
            final String body,
            final String host,
            final String headers)
            throws IOException {
        final String wire =
                method
                        + " "
                        + path
                        + " HTTP/1.1\r\nHost: "
                        + host
                        + "\r\n"
                        + headers
                        + (token.isEmpty() ? "" : "Authorization: Bearer " + token + "\r\n")
                        + "Content-Length: "
                        + body.getBytes(StandardCharsets.UTF_8).length
                        + "\r\n\r\n"
                        + body;
        final GateRequest read =
                Objects.requireNonNull(
                        GateRequest.read(
                                new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8))));
        return GateService.Request.of(read);
    }

    /** Harm guarded: a foreign account signs in by password, token, or registration. */
    @Test
    void foreignAccountsNeverReachLoginOrRegistration() throws Exception {
        for (final String user :
                List.of(
                        "bob",
                        "@x.bob:example.org",
                        "@.bob:example.org",
                        "porelo",
                        "Alice",
                        "a b",
                        "x..alice")) {
            final String body =
                    MatrixClient.JSON
                            .createObjectNode()
                            .put("type", "m.login.password")
                            .put("user", user)
                            .put("password", Accounts.secret())
                            .toString();
            assertThat(request("POST", "/_matrix/client/v3/login", "", body))
                    .as("foreign password login")
                    .isEqualTo(403);
            assertThat(
                            request(
                                    "POST",
                                    "/_matrix/client/v3/register",
                                    "",
                                    MatrixClient.JSON
                                            .createObjectNode()
                                            .put("username", user)
                                            .toString()))
                    .as("foreign registration")
                    .isEqualTo(400);
            assertThat(
                            request(
                                    "GET",
                                    "/_matrix/client/v3/register/available?username="
                                            + Ask.segment(user),
                                    "",
                                    ""))
                    .as("asking about a foreign name")
                    .isEqualTo(400);
        }
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/login",
                                "",
                                "{\"type\":\"m.login.token\",\"token\":\"unissued\"}"))
                .as("an upstream login token is not a gate token")
                .isEqualTo(403);
        assertThat(calls).as("nothing was sent upstream").isEmpty();
    }

    /** Harm guarded: an unbound bearer or query token reaches a protected endpoint. */
    @Test
    void everyTokenIsBoundAndItsCacheIsBounded() throws Exception {
        identity = "@x.bob:example.org";
        assertThat(request("GET", "/_matrix/client/v3/sync", Accounts.secret(), ""))
                .as("foreign bearer")
                .isEqualTo(403);
        assertThat(
                        request(
                                "GET",
                                "/_matrix/client/v3/sync?access_token=" + Accounts.secret(),
                                "",
                                ""))
                .as("foreign query token")
                .isEqualTo(403);
        assertThat(calls).as("only identity calls").allMatch(path -> path.endsWith("whoami"));
        identity = "@alice:example.org";
        calls.clear();
        final String first = Accounts.secret();
        assertThat(request("GET", "/_matrix/client/v3/sync", first, ""))
                .as("own bearer")
                .isEqualTo(200);
        assertThat(request("GET", "/_matrix/client/v3/sync", first, ""))
                .as("cached identity")
                .isEqualTo(200);
        for (int i = 0; i < 64; i++) {
            request("GET", "/_matrix/client/v3/sync", Accounts.secret(), "");
        }
        request("GET", "/_matrix/client/v3/sync", first, "");
        assertThat(calls.stream().filter(path -> path.endsWith("whoami")).count())
                .as("old identity is evicted after 64 different tokens")
                .isEqualTo(66);
    }

    /**
     * Harm guarded: a second person gets an account through the gate and then acts past it over the
     * port left open, where no lock, expulsion or alias rule holds.
     */
    @Test
    void whileThePortIsOpenNobodyIsAdmitted() throws Exception {
        final Path conf = HomeserverConf.directory(env).resolve("homeserver.conf");
        assertThat(request("GET", "/_matrix/client/versions", "", ""))
                .as("port closed")
                .isEqualTo(200);
        calls.clear();
        for (final String open :
                List.of(
                        "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8008\n",
                        "PORELO_MATRIX_GATE=1\n",
                        // The gate's lines taken out while a gate still runs.
                        "PORELO_MATRIX_PORT=8008\n")) {
            Files.writeString(conf, open);
            assertThat(request("GET", "/_matrix/client/versions", "", ""))
                    .as("port open by %s", open)
                    .isEqualTo(403);
            assertThat(
                            request(
                                    "POST",
                                    "/_matrix/client/v3/register",
                                    "",
                                    "{\"username\":\"alice\"}"))
                    .as("no account is made")
                    .isEqualTo(403);
        }
        assertThat(calls).as("nothing reaches the homeserver").isEmpty();
    }

    /**
     * Harm guarded: the homeserver account's own login is served through a gate configured with the
     * port open, so the gate stands as though it guarded a homeserver every local account reaches
     * past it.
     */
    @Test
    void whileThePortIsOpenTheHomeserversOwnAccountIsRefusedToo() throws Exception {
        Files.writeString(group, "porelo-people:x:101:alice,matrix\n");
        final List<String> reached = new ArrayList<>();
        final GateService own =
                new GateService(
                        "matrix",
                        HomeserverConf.directory(env),
                        group,
                        new GateService.Backend() {
                            @Override
                            public GateResponse exchange(
                                    final String token,
                                    final Ask ask,
                                    final @Nullable JsonNode body) {
                                final String path = address(ask);

                                reached.add(path);
                                return new GateResponse(200, MatrixClient.JSON.createObjectNode());
                            }

                            @Override
                            public GateResponse passwordLogin(final GateRequest request) {
                                reached.add(request.path());
                                return new GateResponse(200, MatrixClient.JSON.createObjectNode());
                            }

                            @Override
                            public GateService.Passed forward(
                                    final GateRequest request, final OutputStream out)
                                    throws IOException {
                                reached.add(request.path());
                                new GateResponse(200, MatrixClient.JSON.createObjectNode())
                                        .write(out, false);
                                return new GateService.Passed(200, "");
                            }

                            @Override
                            public MatrixClient client(final String token) {
                                throw new AssertionError("no client of the homeserver is made");
                            }

                            @Override
                            public void hold() {
                                reached.add("hold");
                            }
                        },
                        new GateLoginTokens(
                                GateFiles.directory(env).resolve("login-tokens"),
                                java.time.Clock.systemUTC()));
        final GateService.Request versions =
                record("GET", "/_matrix/client/versions", "", "", "localhost", "");
        assertThat(own.answer(versions))
                .as("the own account is served while the port is closed")
                .isInstanceOf(GateService.Answer.Forwarded.class);

        Files.writeString(
                HomeserverConf.directory(env).resolve("homeserver.conf"),
                "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8008\n");
        reached.clear();

        assertThat(own.answer(versions))
                .as("the own account while the port is open")
                .isInstanceOfSatisfying(
                        GateService.Answer.Own.class,
                        answer -> assertThat(answer.response().status()).isEqualTo(403));
        assertThat(reached).as("nothing reaches the homeserver").isEmpty();
    }

    /** Harm guarded: locking or expulsion leaves an open connection authorized. */
    @Test
    void groupAndExpulsionAreReadAtEveryRequest() throws Exception {
        assertThat(request("GET", "/_matrix/client/versions", "", ""))
                .as("admitted")
                .isEqualTo(200);
        calls.clear();
        Files.writeString(group, "porelo-people:x:101:\n");
        assertThat(request("GET", "/_matrix/client/versions", "", "")).as("locked").isEqualTo(403);
        Files.writeString(group, "porelo-people:x:101:alice\n");
        final Path expelled =
                Files.createDirectories(HomeserverConf.directory(env).resolve(Expel.DIRECTORY));
        Files.createFile(expelled.resolve("alice"));
        assertThat(request("GET", "/_matrix/client/versions", "", ""))
                .as("expelled")
                .isEqualTo(403);
        assertThat(calls).as("refused uid reaches no upstream").isEmpty();
    }

    /** Harm guarded: a homeserver's unexpected login answer releases a foreign session. */
    @Test
    void anUnexpectedLoginAccountIsLoggedOutAndNeverAnswered() throws Exception {
        identity = "@bob:example.org";
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/login",
                                "",
                                "{\"type\":\"m.login.password\",\"user\":\"alice\",\"password\":\"fixture\"}"))
                .as("unexpected user is refused")
                .isEqualTo(403);
        assertThat(calls)
                .as("new device was logged out")
                .containsExactly("/_matrix/client/v3/login", "/_matrix/client/v3/logout");
    }

    /**
     * Harm guarded: callers become administrators before host preparation or bypass the API
     * allowlist.
     */
    @Test
    void noRegistrationBeforePreparationAndNoAdministrativeApi() throws Exception {
        Files.delete(GateFiles.directory(env).resolve("admin-token"));
        assertThat(request("POST", "/_matrix/client/v3/register", "", "{\"username\":\"alice\"}"))
                .as("administrator must already exist")
                .isEqualTo(403);
        assertThat(request("GET", "/_synapse/admin/v1/users", "", ""))
                .as("admin API is hidden")
                .isEqualTo(404);
        assertThat(request("GET", "/_matrix/client/v3/sync", "", ""))
                .as("missing bearer")
                .isEqualTo(401);
        assertThat(calls).as("no upstream activity").isEmpty();
    }

    /**
     * Harm guarded: registration leaks an administrator token or skips the client's password stage.
     */
    @Test
    void ownRegistrationRequiresDummyAndNeverReplacesATakenName() throws Exception {
        assertThat(request("POST", "/_matrix/client/v3/register", "", "{\"username\":\"alice\"}"))
                .as("UIA challenge")
                .isEqualTo(401);
        final JsonNode challenge =
                MatrixClient.JSON.readTree(
                        lastAnswer.substring(lastAnswer.indexOf("\r\n\r\n") + 4));
        assertThat(challenge.path("flows").get(0).path("stages").get(0).asText())
                .as("only dummy is offered")
                .isEqualTo("m.login.dummy");
        calls.clear();
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/register",
                                "",
                                "{\"username\":\"task.alice\",\"password\":\"fixture\",\"auth\":{\"type\":\"m.login.dummy\"}}"))
                .as("own task registration")
                .isEqualTo(200);
        assertThat(lastAnswer.contains(adminToken))
                .as("administrator credential is private")
                .isFalse();
        assertThat(calls)
                .as("password reaches only the admin creation and the client login")
                .anyMatch(path -> path.startsWith("/_synapse/admin/v2/users/"));
        taken = true;
        calls.clear();
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/register",
                                "",
                                "{\"username\":\"alice\",\"password\":\"fixture\",\"auth\":{\"type\":\"m.login.dummy\"}}"))
                .as("taken user")
                .isEqualTo(400);
        assertThat(calls)
                .as("no password reset")
                .noneMatch(path -> path.startsWith("/_synapse/admin/v2/users/"));
    }

    /**
     * Harm guarded: a page on another local name, or one that fetches instead of navigating,
     * receives or reads the person's login token; or a client's own listener gets none.
     */
    @Test
    void ssoAnswersOnlyANavigationBackToTheForwardOrAListenerOnThePersonsComputer()
            throws Exception {
        final String forward = "walk.localhost:8448";
        assertThat(sso("http://walk.localhost:8448/callback", forward, ""))
                .as("a page at the forward the request came in on")
                .isEqualTo(302);
        assertThat(sso("http://127.0.0.1:3001/login", forward, ""))
                .as("a client's listener on the person's computer")
                .isEqualTo(302);
        for (final String elsewhere :
                List.of(
                        "http://other.localhost:8448/callback",
                        "http://walk.localhost:9999/callback",
                        "https://walk.localhost:8448/callback")) {
            assertThat(sso(elsewhere, forward, ""))
                    .as("a client elsewhere %s", elsewhere)
                    .isEqualTo(400);
        }
        for (final String origin :
                List.of("http://walk.localhost:9999", "http://walk.localhost:8448")) {
            assertThat(
                            sso(
                                    "http://walk.localhost:8448/callback",
                                    forward,
                                    "Origin: " + origin + "\r\n"))
                    .as("a fetch from %s, which could read where it was sent", origin)
                    .isBetween(400, 403);
            assertThat(lastAnswer).as("no token in a refusal").doesNotContain("loginToken");
        }
    }

    /**
     * Harm guarded: a page elsewhere, or on another local port, starts the person's sign-in by
     * navigating their browser to the gate, making their account and a login token.
     */
    @Test
    void ssoIsStartedOnlyByThePersonOrTheForwardsOwnPage() throws Exception {
        final String forward = "walk.localhost:8448";
        for (final String site : List.of("cross-site", "same-site", "Cross-Site", "None")) {
            assertThat(
                            sso(
                                    "http://walk.localhost:8448/callback",
                                    forward,
                                    "Sec-Fetch-Site: " + site + "\r\n"))
                    .as("a sign-in started from %s", site)
                    .isEqualTo(400);
            assertThat(lastAnswer).as(site).doesNotContain("loginToken");
        }
        assertThat(calls).as("no account made, no token asked").isEmpty();
        for (final String site : List.of("none", "same-origin")) {
            assertThat(
                            sso(
                                    "http://walk.localhost:8448/callback",
                                    forward,
                                    "Sec-Fetch-Site: " + site + "\r\n"))
                    .as("a sign-in started from %s", site)
                    .isEqualTo(302);
        }
    }

    private int sso(final String redirect, final String host, final String headers)
            throws Exception {
        return request(
                "GET",
                "/_matrix/client/v3/login/sso/redirect/porelo?redirectUrl=" + Ask.segment(redirect),
                "",
                "",
                host,
                headers);
    }

    /**
     * Harm guarded: Element opened at a room by its alias is sent back without its token, or with
     * the token behind the first {@code #}, where its page does not look for one.
     */
    @Test
    void ssoBackToARoomByItsAliasCarriesTheTokenBeforeTheRoom() throws Exception {
        final String page = "element://vector/webapp/?element-desktop-ssoid=abc";
        final String room = "#/room/#porelo-demo+plan-one:matrix.example.internal";

        assertThat(sso(page + room, "127.0.0.1:8448", "")).as("SSO redirect").isEqualTo(302);

        final String location =
                lastAnswer
                        .lines()
                        .filter(line -> line.startsWith("Location: "))
                        .findFirst()
                        .orElseThrow()
                        .substring(10);
        assertThat(location)
                .as("the page asked for, its token, then the room as it was written")
                .startsWith(page + "&loginToken=")
                .endsWith(room);
        assertThat(location.substring(0, location.length() - room.length()))
                .as("nothing of the token behind a #")
                .doesNotContain("#");
    }

    /** Harm guarded: password or token sign-in bypasses ownership when the homeserver disagrees. */
    @Test
    void ownSsoTokenIsConsumedAndReturnsOnlyThePersonsSession() throws Exception {
        assertThat(
                        request(
                                "GET",
                                "/_matrix/client/v3/login/sso/redirect/porelo?redirectUrl="
                                        + Ask.segment("element://vector/webapp/?x=1#keep"),
                                "",
                                ""))
                .as("SSO redirect")
                .isEqualTo(302);
        final String location =
                lastAnswer
                        .lines()
                        .filter(line -> line.startsWith("Location: "))
                        .findFirst()
                        .orElseThrow()
                        .substring(10);
        assertThat(location.endsWith("#keep")).as("fragment survives").isTrue();
        final String token =
                GateRequest.query(java.net.URI.create(location).getRawQuery()).get("loginToken");
        final String credentials =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("type", "m.login.token")
                        .put("token", token)
                        .toString();
        assertThat(request("POST", "/_matrix/client/v3/login", "", credentials))
                .as("own single-use gate token")
                .isEqualTo(200);
        final JsonNode session =
                MatrixClient.JSON.readTree(
                        lastAnswer.substring(lastAnswer.indexOf("\r\n\r\n") + 4));
        assertThat(session.path("user_id").asText())
                .as("person's identity")
                .isEqualTo("@alice:example.org");
        assertThat(session.path("device_id").asText())
                .as("device obtained from whoami")
                .isEqualTo("device");
        assertThat(session.path("home_server").asText())
                .as("homeserver name")
                .isEqualTo("example.org");
        assertThat(lastAnswer.contains(adminToken))
                .as("administrator credential never leaves")
                .isFalse();
        calls.clear();
        assertThat(request("POST", "/_matrix/client/v3/login", "", credentials))
                .as("no replay")
                .isEqualTo(403);
        assertThat(calls).as("replay makes no upstream call").isEmpty();
    }

    /**
     * Harm guarded: Element stops the person in a plan's chat with questions about recovery and key
     * storage, or a sign-in goes on with the marks missing and nobody told.
     */
    @Test
    void aTokenSignInMarksRecoveryAndKeyStorageOffAsThePerson() throws Exception {
        assertThat(request("POST", "/_matrix/client/v3/login", "", ssoCredentials()))
                .as("sign-in with the gate's token")
                .isEqualTo(200);
        final String user = "/_matrix/client/v3/user/%40alice%3Aexample.org/account_data/";
        assertThat(accountData)
                .as("the person's own account data, each mark off")
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of(
                                user + "io.element.recovery", "{\"enabled\":false}",
                                user + "m.key_backup", "{\"enabled\":false}",
                                user + "m.org.matrix.custom.backup_disabled",
                                        "{\"disabled\":true}"));
        assertThat(accountDataTokens)
                .as("written as the person, never as the administrator")
                .containsOnly(sessionToken);

        accountData.clear();
        assertThat(request("POST", "/_matrix/client/v3/login", "", ssoCredentials()))
                .as("a second sign-in of the same account")
                .isEqualTo(200);
        assertThat(accountData).as("marked again on each sign-in").hasSize(3);
    }

    /**
     * Harm guarded: a sign-in whose marks the homeserver refused hands out a session anyway, or
     * leaves the session it was issued open with nobody holding it.
     */
    @Test
    void aRefusedMarkEndsTheSessionAndPassesTheHomeserversAnswer() throws Exception {
        accountDataStatus = 429;
        calls.clear();
        assertThat(request("POST", "/_matrix/client/v3/login", "", ssoCredentials()))
                .as("the homeserver's refusal")
                .isEqualTo(429);
        assertThat(lastAnswer)
                .as("the homeserver's own words, and no session")
                .contains("M_LIMIT_EXCEEDED")
                .doesNotContain(sessionToken);
        assertThat(calls).as("the issued session ended").contains("/_matrix/client/v3/logout");
    }

    /**
     * Harm guarded: a sign-in whose marks could not be written because the homeserver went away
     * leaves the session it was issued open, with nobody holding it.
     */
    @Test
    void aMarkThatCannotBeWrittenEndsTheSessionAndFailsTheSignIn() throws Exception {
        final String credentials = ssoCredentials();
        accountDataUnreachable = true;
        calls.clear();
        assertThatThrownBy(() -> request("POST", "/_matrix/client/v3/login", "", credentials))
                .as("the sign-in fails loud")
                .hasMessageContaining("the homeserver went away");
        assertThat(calls).as("the issued session ended").contains("/_matrix/client/v3/logout");
    }

    /**
     * Harm guarded: a refused sign-in leaves its session open on the homeserver while the gate says
     * nothing about it.
     */
    @Test
    void aSessionTheHomeserverWillNotEndFailsTheSignInLoud() throws Exception {
        final String credentials = ssoCredentials();
        accountDataStatus = 429;
        logoutStatus = 500;
        assertThatThrownBy(() -> request("POST", "/_matrix/client/v3/login", "", credentials))
                .as("the sign-in fails loud, naming what the homeserver answered")
                .hasMessageContaining("homeserver kept a session the gate ended: 500");
    }

    /**
     * Harm guarded: the person's own account, signed in or made with a password through the gate,
     * meets Element's questions about recovery and key storage; or a task's account is changed.
     */
    @Test
    void aPasswordSignInOrRegistrationOfThePersonsOwnAccountIsMarkedToo() throws Exception {
        final String password =
                "{\"type\":\"m.login.password\",\"identifier\":{\"type\":\"m.id.user\","
                        + "\"user\":\"%s\"},\"password\":\"fixture\"}";
        assertThat(request("POST", "/_matrix/client/v3/login", "", password.formatted("alice")))
                .as("the person's password sign-in")
                .isEqualTo(200);
        assertThat(accountData).as("the person's account marked").hasSize(3);

        accountData.clear();
        identity = "@porelo.alice:example.org";
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/login",
                                "",
                                password.formatted("porelo.alice")))
                .as("the person's Porelo signs in")
                .isEqualTo(200);
        assertThat(accountData).as("a task's or Porelo's account left as it is").isEmpty();

        identity = "@alice:example.org";
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/register",
                                "",
                                "{\"username\":\"alice\",\"password\":\"fixture\","
                                        + "\"auth\":{\"type\":\"m.login.dummy\"}}"))
                .as("the person registers their own account")
                .isEqualTo(200);
        assertThat(accountData).as("the new account marked").hasSize(3);
    }

    /** Signs in through the gate's SSO and gives the token login's body. */
    private String ssoCredentials() throws Exception {
        assertThat(
                        request(
                                "GET",
                                "/_matrix/client/v3/login/sso/redirect/porelo?redirectUrl="
                                        + Ask.segment("element://vector/webapp/"),
                                "",
                                ""))
                .as("SSO redirect")
                .isEqualTo(302);
        final String location =
                lastAnswer
                        .lines()
                        .filter(line -> line.startsWith("Location: "))
                        .findFirst()
                        .orElseThrow()
                        .substring(10);
        return MatrixClient.JSON
                .createObjectNode()
                .put("type", "m.login.token")
                .put(
                        "token",
                        GateRequest.query(java.net.URI.create(location).getRawQuery())
                                .get("loginToken"))
                .toString();
    }

    /** Harm guarded: token validation failure falls through to a protected homeserver request. */
    @Test
    void failedWhoamiIsReturnedWithoutPassingTheRequest() throws Exception {
        identityStatus = 401;
        assertThat(request("GET", "/_matrix/client/v3/sync", Accounts.secret(), ""))
                .as("upstream refusal")
                .isEqualTo(401);
        assertThat(calls)
                .as("only whoami was attempted")
                .containsExactly("/_matrix/client/v3/account/whoami");
    }

    /** Harm guarded: a media upload or other version of a client route bypasses the token check. */
    @Test
    void missingTokensAndUnknownLoginTypesAreRefused() throws Exception {
        for (final String path :
                List.of(
                        "/_matrix/media/v3/upload",
                        "/_matrix/client/v3/rooms",
                        "/_matrix/client/v1/profile/alice")) {
            assertThat(request("GET", path, "", ""))
                    .as("only pre-login routes are public")
                    .isEqualTo(401);
        }
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/r0/login",
                                "",
                                "{\"type\":\"m.login.application_service\"}"))
                .as("unknown login type")
                .isEqualTo(400);
        assertThat(
                        request(
                                "GET",
                                "/_matrix/client/v3/login/sso/redirect?redirectUrl="
                                        + Ask.segment("javascript:alert(1)"),
                                "",
                                ""))
                .as("unsafe redirect")
                .isEqualTo(400);
        assertThat(calls).as("no upstream requests").isEmpty();
    }

    /** Harm guarded: a reserved alias is claimed through either creation endpoint. */
    @Test
    void reservedAliasesAreCheckedOnBothCreationRoutes() throws Exception {
        final String token = Accounts.secret();
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/createRoom",
                                token,
                                "{\"room_alias_name\":\"porelo-demo\"}"))
                .as("person is no project admin")
                .isEqualTo(403);
        identity = "@porelo.alice:example.org";
        final String projectToken = Accounts.secret();
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/r0/createRoom",
                                projectToken,
                                "{\"room_alias_name\":\"porelo-demo\"}"))
                .as("a project admin's provisioning account makes no project's room")
                .isEqualTo(403);
        assertThat(
                        request(
                                "PUT",
                                "/_matrix/client/v3/directory/room/%23porelo-demo%3Aexample.org",
                                projectToken,
                                "{}"))
                .as("nor takes its alias")
                .isEqualTo(403);
    }

    /** Harm guarded: a failed admin-issued login releases an account of another login. */
    @Test
    void tokenLoginChecksTheIssuedSessionsIdentity() throws Exception {
        final String token =
                new GateLoginTokens(
                                GateFiles.directory(env).resolve("login-tokens"),
                                java.time.Clock.systemUTC())
                        .issue("alice");
        identity = "@bob:example.org";
        final String credentials =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("type", "m.login.token")
                        .put("token", token)
                        .toString();
        assertThat(request("POST", "/_matrix/client/v3/login", "", credentials))
                .as("foreign admin-issued session")
                .isEqualTo(403);
        assertThat(calls).as("new session was logged out").contains("/_matrix/client/v3/logout");
        assertThat(lastAnswer.contains(sessionToken)).as("session never leaves the gate").isFalse();
    }

    /** Harm guarded: a malformed body skips alias inspection. */
    @Test
    void aMalformedAliasBodyIsABadRequest() throws Exception {
        assertThat(request("POST", "/_matrix/client/v3/createRoom", Accounts.secret(), "{invalid"))
                .as("malformed JSON")
                .isEqualTo(400);
        assertThat(calls)
                .as("no room request was forwarded")
                .containsExactly("/_matrix/client/v3/account/whoami");
    }

    /**
     * Harm guarded: a normal client's password-first UIA request can never register its own
     * account.
     */
    @Test
    void passwordFirstRegistrationStillOffersTheDummyStage() throws Exception {
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/register",
                                "",
                                "{\"username\":\"alice\",\"password\":\"fixture\"}"))
                .as("initial password-first UIA request")
                .isEqualTo(401);
        final JsonNode challenge =
                MatrixClient.JSON.readTree(
                        lastAnswer.substring(lastAnswer.indexOf("\r\n\r\n") + 4));
        assertThat(challenge.path("flows").get(0).path("stages").get(0).asText())
                .as("dummy stage is advertised")
                .isEqualTo("m.login.dummy");
        assertThat(calls)
                .as("challenge creates no account")
                .noneMatch(path -> path.startsWith("/_synapse/admin/v2/users/"));
    }

    /** Harm guarded: a trailing slash, routed by the homeserver as the bare path, skips a check. */
    @Test
    void aTrailingSlashIsTheSameEndpoint() throws Exception {
        final String token = Accounts.secret();
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/createRoom/",
                                token,
                                "{\"room_alias_name\":\"porelo-demo\"}"))
                .as("reserved alias behind a slash")
                .isEqualTo(403);
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/login/",
                                token,
                                "{\"type\":\"m.login.password\",\"user\":\"bob\",\"password\":\"x\"}"))
                .as("foreign login behind a slash")
                .isEqualTo(403);
    }

    /**
     * Harm guarded: a browser page rebound to loopback acts as the person through their forward.
     */
    @Test
    void aForeignHostIsRefused() throws Exception {
        assertThat(request("GET", "/_matrix/client/versions", "", "", "evil.example.org"))
                .isEqualTo(400);
        assertThat(calls).as("nothing passed").isEmpty();
    }

    /** Harm guarded: a web page in the person's browser acts through the gate. */
    @Test
    void aForeignOriginIsRefusedBeforeAnythingIsAsked() throws Exception {
        for (final String origin : List.of("https://evil.example", "http://walk.localhost:9999")) {
            assertThat(
                            request(
                                    "POST",
                                    "/_matrix/client/v3/register",
                                    "",
                                    "{\"username\":\"alice\"}",
                                    "walk.localhost:8448",
                                    "Origin: " + origin + "\r\n"))
                    .as(origin)
                    .isEqualTo(403);
        }
        assertThat(calls).as("nothing was sent upstream").isEmpty();
    }

    /** Harm guarded: an answer with a body to a HEAD request desynchronizes the connection. */
    @Test
    void headIsRefused() throws Exception {
        assertThat(request("HEAD", "/_matrix/client/versions", "", "")).isEqualTo(400);
    }

    /** Harm guarded: an account with an empty password, which anybody signs in to. */
    @Test
    void anEmptyPasswordIsRefused() throws Exception {
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/register",
                                "",
                                "{\"username\":\"alice\",\"password\":\"\",\"auth\":{\"type\":\"m.login.dummy\"}}"))
                .isEqualTo(400);
    }

    /** Harm guarded: Element asks a person for a password nobody knows. */
    @Test
    void theLoginListOffersOnlyTheHostsLogin() throws Exception {
        assertThat(request("GET", "/_matrix/client/v3/login", "", "")).isEqualTo(200);
        final JsonNode flows =
                MatrixClient.JSON
                        .readTree(lastAnswer.substring(lastAnswer.indexOf("\r\n\r\n") + 4))
                        .path("flows");
        assertThat(flows.findValuesAsText("type")).containsExactly("m.login.sso", "m.login.token");
    }

    /** Harm guarded: Element refuses a homeserver whose sign-in discovery answers 401. */
    @Test
    void elementsSignInDiscoveryReachesTheHomeserver() throws Exception {
        for (final String path :
                List.of(
                        "/_matrix/client/v1/auth_metadata",
                        "/_matrix/client/unstable/org.matrix.msc2965/auth_issuer")) {
            assertThat(request("GET", path, "", "")).as(path).isEqualTo(200);
        }
        assertThat(calls).hasSize(2);
    }

    private static final String ALIAS_PATH = "/_matrix/client/v3/directory/room/";

    private void assertNothingOfTheAliasIsForwarded() {
        assertThat(calls)
                .as("nothing forwarded")
                .noneMatch(path -> path.contains("directory/room"));
    }

    /** Harm guarded: a person takes a project's reserved alias, and with it the project's room. */
    @Test
    void aPutOfAReservedAliasIsRefusedToEveryClient() throws Exception {
        final String path = ALIAS_PATH + "%23porelo-demo%3Aexample.org";
        assertThat(request("PUT", path, Accounts.secret(), "{}")).as("person").isEqualTo(403);
        assertNothingOfTheAliasIsForwarded();
        identity = "@porelo.alice:example.org";
        assertThat(request("PUT", path, Accounts.secret(), "{}"))
                .as("a project admin's provisioning account")
                .isEqualTo(403);
        assertNothingOfTheAliasIsForwarded();
    }

    /** Harm guarded: another form of the same path passes the alias check by. */
    @Test
    void anAliasNotInTheFormOfOneIsRefusedAndOnlyAPutIsChecked() throws Exception {
        final String token = Accounts.secret();
        for (final String alias : List.of("porelo-demo%3Aexample.org", "%23%3Aexample.org")) {
            assertThat(request("PUT", ALIAS_PATH + alias, token, "{}")).as(alias).isEqualTo(403);
        }
        assertNothingOfTheAliasIsForwarded();
        assertThat(request("PUT", ALIAS_PATH + "%23a%3Aexample.org", token, "{}"))
                .as("the shortest alias of nobody's")
                .isEqualTo(200);
        assertThat(request("GET", ALIAS_PATH + "%23porelo-demo%3Aexample.org", token, ""))
                .as("reading a reserved alias changes nothing")
                .isEqualTo(200);
    }

    /** Harm guarded: a reserved alias under a name no project could have lets a client by. */
    @Test
    void aReservedAliasIsRefusedWhateverNameFollowsIt() throws Exception {
        identity = "@porelo.alice:example.org";
        final String create = "/_matrix/client/v3/createRoom";
        assertThat(
                        request(
                                "POST",
                                create,
                                Accounts.secret(),
                                "{\"room_alias_name\":\"porelo-A B\"}"))
                .as("no project's name")
                .isEqualTo(403);
        assertThat(calls).as("nothing forwarded").noneMatch(path -> path.equals(create));
    }

    /** Harm guarded: a second name in a login, which the homeserver may take for the account. */
    @Test
    void aLoginNamingAnyoneElseOrAnotherIdentifierIsRefused() throws Exception {
        final String login = "/_matrix/client/v3/login";
        assertThat(
                        request(
                                "POST",
                                login,
                                "",
                                "{\"type\":\"m.login.password\",\"user\":\"bob\",\"password\":\"x\","
                                        + "\"identifier\":{\"type\":\"m.id.user\",\"user\":\"alice\"}}"))
                .as("the caller in the identifier, another as the user")
                .isEqualTo(403);
        assertThat(
                        request(
                                "POST",
                                login,
                                "",
                                "{\"type\":\"m.login.password\",\"password\":\"x\","
                                        + "\"identifier\":{\"type\":\"m.id.phone\",\"user\":\"alice\"}}"))
                .as("an identifier of another type")
                .isEqualTo(403);
        assertThat(request("POST", login, "", "no json")).as("no JSON").isEqualTo(400);
        assertThat(calls).as("none reaches the homeserver").isEmpty();
        assertThat(
                        request(
                                "POST",
                                login,
                                "",
                                "{\"type\":\"m.login.password\",\"user\":\"alice\",\"password\":\"x\","
                                        + "\"identifier\":{\"type\":\"m.id.user\",\"user\":\"alice\"}}"))
                .as("the caller, named twice")
                .isEqualTo(200);
    }

    /** Harm guarded: a refused sign-in answered as if the gate had a session to give. */
    @Test
    void aHomeserversRefusedLoginIsAnsweredWithNoSession() throws Exception {
        loginStatus = 403;
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/login",
                                "",
                                "{\"type\":\"m.login.password\",\"user\":\"alice\",\"password\":\"x\"}"))
                .as("wrong password")
                .isEqualTo(403);
        assertThat(lastAnswer).doesNotContain("access_token");
        assertThat(calls).as("nothing to log out").containsExactly("/_matrix/client/v3/login");
        final String token =
                new GateLoginTokens(
                                GateFiles.directory(env).resolve("login-tokens"),
                                java.time.Clock.systemUTC())
                        .issue("alice");
        adminLoginStatus = 403;
        assertThat(
                        request(
                                "POST",
                                "/_matrix/client/v3/login",
                                "",
                                "{\"type\":\"m.login.token\",\"token\":\"" + token + "\"}"))
                .as("the administrator's login refused")
                .isEqualTo(502);
        assertThat(lastAnswer)
                .as("nothing of what the administrator's API said")
                .contains("M_UNKNOWN")
                .doesNotContain("access_token", ADMIN_DETAIL);
        assertThat(lastReason)
                .as("why, for the log")
                .isEqualTo("signing the login in answered 403 M_UNKNOWN: " + ADMIN_DETAIL);
    }

    /** Harm guarded: a group file nobody can read admits whoever asks. */
    @Test
    void aGroupFileThatCannotBeReadAdmitsNobody() throws Exception {
        Files.delete(group);
        assertThat(request("GET", "/_matrix/client/versions", "", "")).isEqualTo(403);
        assertThat(calls).as("nothing passed").isEmpty();
    }

    private String registration(final String username) {
        return MatrixClient.JSON
                .createObjectNode()
                .put("username", username)
                .put("password", "fixture")
                .set("auth", MatrixClient.JSON.createObjectNode().put("type", "m.login.dummy"))
                .toString();
    }

    private int register(final String body) throws Exception {
        return request("POST", "/_matrix/client/v3/register", "", body);
    }

    private void assertNoAccountWasMade() {
        assertThat(calls)
                .as("no account made")
                .noneMatch(path -> path.startsWith("/_synapse/admin/v2/users/"));
    }

    /** Harm guarded: a registration on another server's name, or in a form the gate cannot read. */
    @Test
    void aRegistrationInAnotherNameOrFormIsRefused() throws Exception {
        assertThat(register(registration("@alice:other.example.org")))
                .as("the caller's name on another server")
                .isEqualTo(400);
        assertThat(lastAnswer).contains("M_INVALID_USERNAME");
        assertThat(calls)
                .as("not even asked about")
                .noneMatch(p -> p.contains("username_available"));
        assertThat(register("no json")).as("no JSON").isEqualTo(400);
        assertThat(lastAnswer).contains("M_BAD_JSON");
        assertThat(
                        register(
                                "{\"username\":\"alice\",\"password\":\"x\","
                                        + "\"auth\":{\"type\":\"m.login.other\"}}"))
                .as("another stage than the one offered")
                .isEqualTo(400);
        assertThat(lastAnswer).contains("M_BAD_JSON");
        assertThat(register("{\"username\":\"alice\",\"password\":1}"))
                .as("a password that is no text")
                .isEqualTo(400);
        assertThat(lastAnswer).contains("M_BAD_JSON");
        assertNoAccountWasMade();
    }

    /** Harm guarded: a name someone holds is reset instead of refused, also between two asks. */
    @Test
    void aTakenNameIsRefusedHoweverTheHomeserverSaysSo() throws Exception {
        answeredNotAvailable = true;
        assertThat(register(registration("alice"))).as("answered not available").isEqualTo(400);
        assertThat(lastAnswer).contains("M_USER_IN_USE");
        assertNoAccountWasMade();
        answeredNotAvailable = false;
        takenAtSecondAsk = true;
        asked = 0;
        assertThat(register(registration("alice"))).as("taken since the first ask").isEqualTo(400);
        assertThat(lastAnswer).contains("M_USER_IN_USE");
        assertNoAccountWasMade();
    }

    /** Harm guarded: what the administrator's API answers reaches the caller. */
    @Test
    void aFailedCreationIsAnsweredOnlyAsAFailureAndNoLoginFollows() throws Exception {
        createStatus = 500;
        assertThat(register(registration("alice"))).as("creation failed").isEqualTo(502);
        assertThat(lastAnswer).as("what creation said").doesNotContain(ADMIN_DETAIL);
        assertThat(lastReason)
                .as("why creation failed, for the log")
                .isEqualTo("making the account alice answered 500 M_UNKNOWN: " + ADMIN_DETAIL);
        assertThat(calls).as("no login").noneMatch(path -> path.endsWith("/v3/login"));
        availabilityStatus = 500;
        calls.clear();
        assertThat(register(registration("alice"))).as("asking failed").isEqualTo(502);
        assertThat(lastAnswer).as("what asking said").doesNotContain(ADMIN_DETAIL);
        assertThat(lastReason)
                .as("why asking failed, for the log")
                .isEqualTo("asking whether alice is free answered 500 M_UNKNOWN: " + ADMIN_DETAIL);
        assertNoAccountWasMade();
    }

    /** Harm guarded: the homeserver's own answer to a login reaches the caller unfiltered. */
    @Test
    void aRegistrationAnswersOnlyTheSessionTheGateBuilt() throws Exception {
        for (final int created : List.of(200, 201)) {
            createStatus = created;
            assertThat(register(registration("@alice:example.org")))
                    .as("created with %d, the full name of this server", created)
                    .isEqualTo(200);
            assertThat(lastAnswer).contains("access_token").doesNotContain(INTERNAL_ADDRESS);
        }
    }

    /** Harm guarded: a sign-in made for an account the homeserver did not confirm. */
    @Test
    void aRegistrationWhoseLoginIsRefusedHasNoSession() throws Exception {
        loginStatus = 403;
        assertThat(register(registration("alice"))).isEqualTo(403);
        assertThat(lastAnswer).doesNotContain("access_token");
    }

    /** Harm guarded: a sign-in overwrites an existing account, or goes on after a failure. */
    @Test
    void aSignInCreatesOnlyAnAbsentAccountAndStopsAtAFailure() throws Exception {
        final String redirect = "element://vector/login";
        taken = true;
        assertThat(sso(redirect, "localhost", "")).as("existing account").isEqualTo(302);
        assertThat(lastAnswer).contains("loginToken=");
        assertNoAccountWasMade();
        taken = false;
        availabilityStatus = 500;
        assertThat(sso(redirect, "localhost", "")).as("asking failed").isEqualTo(502);
        assertThat(lastAnswer).doesNotContain("loginToken");
        assertNoAccountWasMade();
        availabilityStatus = 200;
        createStatus = 500;
        assertThat(sso(redirect, "localhost", "")).as("creation failed").isEqualTo(502);
        assertThat(lastAnswer).doesNotContain("loginToken");
        createStatus = 201;
        assertThat(sso(redirect, "localhost", "")).as("created").isEqualTo(302);
        assertThat(lastAnswer).contains("loginToken=");
    }

    /**
     * Harm guarded: a person signing in while the host's helper makes their account, named, is
     * refused, though the account is theirs either way.
     */
    @Test
    void aSignInWhoseAccountIsMadeMeanwhileGetsItsToken() throws Exception {
        takenAtSecondAsk = true;
        asked = 0;

        assertThat(sso("element://vector/login", "localhost", ""))
                .as("made between the gate's two asks")
                .isEqualTo(302);
        assertThat(lastAnswer).contains("loginToken=");
        assertNoAccountWasMade();
    }

    /**
     * Harm guarded: a failure inside the gate answered as if it were the homeserver's, or with what
     * the failure says.
     */
    @Test
    void anAdministratorTokenThatIsNotTheAdministratorsFailsTheRequest() throws Exception {
        GateFiles.write(GateFiles.directory(env).resolve("admin-token"), Accounts.secret(), true);
        identity = "@alice:example.org";
        assertThatThrownBy(
                        () ->
                                service.answer(
                                        record(
                                                "POST",
                                                "/_matrix/client/v3/register",
                                                "",
                                                registration("alice"),
                                                "localhost",
                                                "")))
                .isInstanceOf(IOException.class)
                .hasMessage("the gate token is not the administrator's");
        assertNoAccountWasMade();
    }

    /** Harm guarded: a token or password read in a log line that names the request. */
    @Test
    void aRequestsTextNamesNoTokenAndNoBody() throws Exception {
        final String token = Accounts.secret();
        final String password = Accounts.secret();
        final String text =
                record(
                                "POST",
                                "/_matrix/client/v3/register",
                                token,
                                "{\"username\":\"alice\",\"password\":\"" + password + "\"}",
                                "localhost",
                                "")
                        .toString();
        assertThat(text).contains("/_matrix/client/v3/register").doesNotContain(token, password);
    }

    private static String address(final Ask ask) {
        try {
            return ask.address();
        } catch (final Ask.Refused ex) {
            throw new AssertionError(ex);
        }
    }

    /** Harm guarded: a gate without its token refuses every newcomer, and nobody learns why. */
    @Test
    void aRegistrationWithoutTheAdministratorsTokenSaysSoToTheLogAlone() throws Exception {
        Files.delete(GateFiles.directory(env).resolve("admin-token"));
        assertThat(register(registration("alice"))).isEqualTo(403);
        assertThat(lastReason).isEqualTo("the gate keeps no administrator token");
        assertThat(lastAnswer).doesNotContain("administrator");
    }
}
