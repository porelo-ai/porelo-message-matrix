package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AccountsTest {

    /** Harm guarded: a gate's completed registration is refused because it needs no token stage. */
    @Test
    void registrationThroughTheGateNeedsNoToken() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    200,
                    "{\"user_id\":\"@porelo.bob:example.org\",\"access_token\":\"new-session\"}");
            final MatrixClient client =
                    new MatrixClient(new Config(URI.create(homeserver.url()), ""));
            final Accounts.Session account =
                    Accounts.register(client, "porelo.bob", "derived-password", "");
            assertThat(account.userId())
                    .as("the gate's account is accepted")
                    .isEqualTo("@porelo.bob:example.org");
            assertThat(homeserver.requests())
                    .as("the gate handled registration in one request")
                    .hasSize(1);
            assertThat(
                            MatrixClient.JSON
                                    .readTree(homeserver.requests().getFirst().body())
                                    .has("auth"))
                    .as("the client sends no registration token to the gate")
                    .isFalse();
        }
    }

    /** Harm guarded: the gate's dummy stage is answered with an empty token it refuses. */
    @Test
    void registrationThroughTheGateAnswersItsDummyStage() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    401,
                    "{\"flows\":[{\"stages\":[\"m.login.dummy\"]}],\"session\":\"porelo-gate\"}");
            homeserver.answer(
                    200,
                    "{\"user_id\":\"@porelo.bob:example.org\",\"access_token\":\"new-session\"}");
            final MatrixClient client =
                    new MatrixClient(new Config(URI.create(homeserver.url()), ""));
            Accounts.register(client, "porelo.bob", "derived-password", "");
            final var auth =
                    MatrixClient.JSON.readTree(homeserver.requests().getLast().body()).path("auth");
            assertThat(auth.path("type").asText()).as("the dummy stage").isEqualTo("m.login.dummy");
            assertThat(auth.has("token")).as("no token is sent to the gate").isFalse();
        }
    }

    /**
     * Harm guarded: a homeserver that registers only with a token is answered as a gate, and the
     * person learns nothing of what is missing.
     */
    @Test
    void aHomeserverAskingATokenNoneIsKnownForStopsNamingIt() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    401,
                    "{\"flows\":[{\"stages\":[\"m.login.registration_token\"]}],"
                            + "\"session\":\"challenge\"}");
            final MatrixClient client =
                    new MatrixClient(new Config(URI.create(homeserver.url()), ""));
            assertThatThrownBy(() -> Accounts.register(client, "porelo.bob", "password", ""))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure ->
                                    assertThat(failure.exitCode())
                                            .as("a setting, not a refusal to retry")
                                            .isEqualTo(Exit.CONFIG))
                    .hasMessageContaining("registers only with a token");
            assertThat(homeserver.requests())
                    .as("no second request guesses a stage it was not offered")
                    .hasSize(1);
        }
    }

    /**
     * Harm guarded: a registration token goes to a {@code *.localhost} name, which is a host's gate
     * and never needs one.
     */
    @Test
    void aLocalhostNameAskingATokenGetsNone() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    401,
                    "{\"flows\":[{\"stages\":[\"m.login.registration_token\"]}],"
                            + "\"session\":\"challenge\"}");
            final URI gate =
                    URI.create("http://gate.localhost:" + URI.create(homeserver.url()).getPort());
            final MatrixClient client = new MatrixClient(new Config(gate, ""));
            assertThatThrownBy(
                            () ->
                                    Accounts.register(
                                            client,
                                            "porelo.bob",
                                            "password",
                                            "a-registration-token"))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure ->
                                    assertThat(failure.exitCode())
                                            .as("a setting, not a refusal to retry")
                                            .isEqualTo(Exit.CONFIG))
                    .hasMessageContaining("no host's gate");
            assertThat(homeserver.requests())
                    .as("only the challenge's request, without the token")
                    .hasSize(1)
                    .noneMatch(request -> request.body().contains("a-registration-token"));
        }
    }

    /** Harm guarded: a token of another homeserver goes to a gate that never asked for it. */
    @Test
    void aTokenStaysHomeWhereTheHomeserverOffersTheDummyStage() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    401,
                    "{\"flows\":[{\"stages\":[\"m.login.dummy\"]}],\"session\":\"porelo-gate\"}");
            homeserver.answer(
                    200,
                    "{\"user_id\":\"@porelo.bob:example.org\",\"access_token\":\"new-session\"}");
            final MatrixClient client =
                    new MatrixClient(new Config(URI.create(homeserver.url()), ""));
            Accounts.register(client, "porelo.bob", "derived-password", "a-registration-token");
            assertThat(homeserver.requests().getLast().body())
                    .as("the token is not sent")
                    .doesNotContain("a-registration-token");
        }
    }

    /**
     * Harm guarded: a stage that must come after the token reads as an offer of the dummy stage
     * alone, so a homeserver that needs the token is answered without it.
     */
    @Test
    void aDummyStageAfterTheTokenDoesNotReplaceTheToken() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    401,
                    "{\"flows\":[{\"stages\":[\"m.login.registration_token\",\"m.login.dummy\"]}],"
                            + "\"session\":\"s\"}");
            homeserver.answer(
                    200,
                    "{\"user_id\":\"@porelo.bob:example.org\",\"access_token\":\"new-session\"}");
            final MatrixClient client =
                    new MatrixClient(new Config(URI.create(homeserver.url()), ""));
            Accounts.register(client, "porelo.bob", "derived-password", "a-registration-token");
            assertThat(homeserver.requests().getLast().body())
                    .as("the token answers the first stage")
                    .contains("a-registration-token");
        }
    }

    /** Harm guarded: a token goes to a homeserver whose challenge never asked for one. */
    @Test
    void aTokenStaysHomeWhereTheChallengeDoesNotAskForIt() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    401, "{\"flows\":[{\"stages\":[\"m.login.sso\"]}],\"session\":\"s\"}");
            final MatrixClient client =
                    new MatrixClient(new Config(URI.create(homeserver.url()), ""));
            assertThatThrownBy(
                            () ->
                                    Accounts.register(
                                            client,
                                            "porelo.bob",
                                            "password",
                                            "a-registration-token"))
                    .isInstanceOf(Failure.class);
            assertThat(homeserver.requests())
                    .as("the token never left")
                    .hasSize(1)
                    .noneMatch(request -> request.body().contains("a-registration-token"));
        }
    }

    /**
     * Harm guarded: the token challenge of the homeserver behind the gate is bypassed after
     * registration changes.
     */
    @Test
    void registrationElsewhereStillCompletesTheTokenStage() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    401,
                    "{\"flows\":[{\"stages\":[\"m.login.registration_token\"]}],"
                            + "\"session\":\"challenge\"}");
            homeserver.answer(
                    200,
                    "{\"user_id\":\"@porelo.bob:example.org\",\"access_token\":\"new-session\"}");
            final MatrixClient client =
                    new MatrixClient(new Config(URI.create(homeserver.url()), ""));
            Accounts.register(client, "porelo.bob", "derived-password", "registration-token");
            assertThat(homeserver.requests())
                    .as("the server's token challenge is answered")
                    .hasSize(2);
            final var auth =
                    MatrixClient.JSON.readTree(homeserver.requests().getLast().body()).path("auth");
            assertThat(auth.path("type").asText())
                    .as("the token stage is preserved")
                    .isEqualTo("m.login.registration_token");
            assertThat(auth.path("token").asText())
                    .as("the configured token is used")
                    .isEqualTo("registration-token");
        }
    }

    @Test
    @DisplayName(
            "A password is letters and digits only, so the admin room's command never reads one as an option")
    void passwordIsLettersAndDigits() {
        final Set<String> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            final String password = Accounts.password();
            assertThat(password).hasSize(32).matches("[A-Za-z0-9]+");
            seen.add(password);
        }
        assertThat(seen).as("no password twice").hasSize(10_000);
    }

    /**
     * Harm guarded: a login derives its accounts' passwords from its machine's secret and the
     * localpart; a change to the derivation would lock the machine out of every account it already
     * registered.
     */
    @Test
    @DisplayName(
            "A login's account's password is the hex HMAC-SHA256 of the machine's secret over the localpart")
    void derivesPasswordFromMachineSecretAndLocalpart() {
        assertThat(Accounts.password("Jefe", "what do ya want for nothing?"))
                .as("RFC 4231 test case 2")
                .isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
        assertThat(Accounts.password("machine-secret-alpha", "porelo.alpha"))
                .as("a second machine's secret gives a different password for the same localpart")
                .isNotEqualTo(Accounts.password("machine-secret-beta", "porelo.alpha"));
        assertThat(Accounts.password("machine-secret-alpha", "porelo.alpha"))
                .as("each account on the machine gets its own password")
                .isNotEqualTo(Accounts.password("machine-secret-alpha", "porelo-relay-demo.alpha"));
    }

    /** Harm guarded: a token lost, or restored with a copy, goes on working after setup. */
    @Test
    void aProjectAccountEndsEveryEarlierSessionBeforeItLogsInAgain() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"user_id\":\"@porelo.bob:x\",\"access_token\":\"first\"}");
            homeserver.answer(200, "{\"user_id\":\"@porelo.bob:x\",\"access_token\":\"second\"}");
            homeserver.answer(200, "{\"user_id\":\"@porelo.bob:x\",\"access_token\":\"third\"}");

            Accounts.alone(homeserver.client(""), "porelo.bob", "password");

            assertThat(homeserver.requests())
                    .as("signed in, every session ended, signed in again")
                    .extracting(FakeHomeserver.Request::rawPath)
                    .containsExactly(
                            "/_matrix/client/v3/login",
                            "/_matrix/client/v3/logout/all",
                            "/_matrix/client/v3/login");
            assertThat(homeserver.requests().get(1).authorization())
                    .as("whose sessions end")
                    .isEqualTo("Bearer first");
        }
    }

    /** Harm guarded: taking a task out uses up the few sign-ins its next start needs. */
    @Test
    void anAccountIsTakenOutWithTheTokenKeptForIt() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"user_id\":\"@bob:x\"}").answer(200, "{}").answer(200, "{}");

            Accounts.retire(homeserver.client(""), "bob", "word", "kept", "!r:x");

            assertThat(homeserver.requests())
                    .extracting(FakeHomeserver.Request::rawPath)
                    .containsExactly(
                            "/_matrix/client/v3/account/whoami",
                            "/_matrix/client/v3/rooms/%21r%3Ax/leave",
                            "/_matrix/client/v3/logout/all");
            assertThat(homeserver.requests())
                    .extracting(FakeHomeserver.Request::authorization)
                    .containsOnly("Bearer kept");
        }
    }

    /**
     * Harm guarded: an account whose token has ended is never taken out, since the homeserver
     * allows one sign-in at a time and a second is always refused.
     */
    @Test
    void anAccountWhoseTokenHasEndedIsTakenOutWithOneSignIn() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(401, "{\"errcode\":\"M_UNKNOWN_TOKEN\"}")
                    .answer(200, "{\"user_id\":\"@bob:x\",\"access_token\":\"new\"}")
                    .answer(200, "{\"devices\":[{\"device_id\":\"PORELO\"}]}")
                    .answer(200, "{}")
                    .answer(200, "{}");

            Accounts.retire(homeserver.client(""), "bob", "word", "ended", "!r:x");

            assertThat(homeserver.requests())
                    .extracting(FakeHomeserver.Request::rawPath)
                    .containsExactly(
                            "/_matrix/client/v3/account/whoami",
                            "/_matrix/client/v3/login",
                            "/_matrix/client/v3/devices",
                            "/_matrix/client/v3/rooms/%21r%3Ax/leave",
                            "/_matrix/client/v3/logout/all");
            assertThat(homeserver.requests().get(1).body())
                    .as("signed in as the one device, which ends its earlier token at once")
                    .contains("\"device_id\":\"PORELO\"");
            assertThat(homeserver.requests().getLast().authorization()).isEqualTo("Bearer new");
        }
    }

    /** Harm guarded: an earlier token goes on working, and the verb says every one has ended. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"devices\":null}",
                "{\"devices\":{}}",
                "{\"devices\":[{}]}",
                "{\"devices\":[{\"device_id\":\"\"}]}"
            })
    void devicesTheHomeserverDoesNotNameAreNotTakenForEnded(final String devices) throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"user_id\":\"@bob:x\",\"access_token\":\"new\"}")
                    .answer(200, devices)
                    .answer(200, "{}");

            assertThatThrownBy(() -> Accounts.renew(homeserver.client(""), "bob", "word"))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> assertThat(failure.exitCode()).isEqualTo(Exit.PROTOCOL));
            assertThat(homeserver.requests()).as("nothing is deleted").hasSize(2);
        }
    }

    /** Harm guarded: a homeserver whose challenge names no session never ends the others. */
    @Test
    void aChallengeWithoutASessionIsAnsweredWithThePassword() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"user_id\":\"@bob:x\",\"access_token\":\"new\"}")
                    .answer(200, "{\"devices\":[{\"device_id\":\"OLD\"}]}")
                    .answer(401, "{\"flows\":[{\"stages\":[\"m.login.password\"]}]}")
                    .answer(200, "{}");

            Accounts.renew(homeserver.client(""), "bob", "word");

            assertThat(homeserver.requests().getLast().body())
                    .contains("m.login.password")
                    .doesNotContain("session");
        }
    }

    /**
     * Harm guarded: a sign-in refused by the homeserver's limit leaves an account half taken out,
     * or one the next run cannot finish.
     */
    @Test
    void aRefusedSignInChangesNothingAndTheNextRunFinishes() throws Exception {
        final String unknown = "{\"errcode\":\"M_UNKNOWN_TOKEN\"}";
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(401, unknown).answer(429, "{\"errcode\":\"M_LIMIT_EXCEEDED\"}", 2);
            assertThatThrownBy(
                            () ->
                                    Accounts.retire(
                                            homeserver.client(""), "bob", "word", "ended", "!r:x"))
                    .hasMessageContaining("M_LIMIT_EXCEEDED");
            assertThat(homeserver.requests()).as("asked whose token, signed in").hasSize(2);

            homeserver
                    .answer(401, unknown)
                    .answer(200, "{\"user_id\":\"@bob:x\",\"access_token\":\"new\"}")
                    .answer(200, "{\"devices\":[]}")
                    .answer(200, "{}")
                    .answer(200, "{}");
            Accounts.retire(homeserver.client(""), "bob", "word", "ended", "!r:x");
            assertThat(homeserver.requests().getLast().rawPath())
                    .isEqualTo("/_matrix/client/v3/logout/all");
        }
    }

    /** Harm guarded: a person is told that a homeserver refused, and not what it said. */
    @Test
    void aRefusalToAskForANameSaysAllTheHomeserverSaid() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    429,
                    "{\"errcode\":\"M_LIMIT_EXCEEDED\",\"error\":\"Too many requests\","
                            + "\"retry_after_ms\":2000}",
                    2);
            assertThatThrownBy(() -> Accounts.available(homeserver.client(""), "bob"))
                    .hasMessageContaining("429")
                    .hasMessageContaining("M_LIMIT_EXCEEDED")
                    .hasMessageContaining("Too many requests")
                    .hasMessageContaining("to wait 2 s");
        }
    }

    /** Harm guarded: a password a homeserver echoes reaches a person's terminal. */
    @Test
    void aRefusedLoginNeverShowsItsPassword() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(
                    403, "{\"errcode\":\"M_FORBIDDEN\",\"error\":\"no derived-word here\"}");
            assertThatThrownBy(() -> Accounts.login(homeserver.client(""), "bob", "derived-word"))
                    .hasMessageContaining("403 M_FORBIDDEN: no *** here");
        }
    }

    private static final String CHALLENGE =
            "{\"session\":\"s\",\"flows\":[{\"stages\":[\"m.login.dummy\"]}]}";

    /** Harm guarded: an account made, whose only password is thrown away with the failure. */
    @Test
    void anAccountWhoseRegistrationWasNotAnsweredIsTakenByItsPassword() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(401, CHALLENGE)
                    .answer(503, "{}")
                    .answer(502, "{}")
                    .answer(200, "{\"user_id\":\"@bob:x\",\"access_token\":\"taken\"}");
            assertThat(Accounts.register(homeserver.client(""), "bob", "word", "").accessToken())
                    .isEqualTo("taken");
            assertThat(homeserver.requests())
                    .as("registered once, signed in until the homeserver answered")
                    .extracting(FakeHomeserver.Request::rawPath)
                    .containsExactly(
                            "/_matrix/client/v3/register",
                            "/_matrix/client/v3/register",
                            "/_matrix/client/v3/login",
                            "/_matrix/client/v3/login");
        }
    }

    /** Harm guarded: a failed registration is taken for one that made the account. */
    @Test
    void anAccountThatWasNotMadeIsTheRegistrationsFailure() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(401, CHALLENGE)
                    .answer(503, "{\"errcode\":\"M_UNKNOWN\",\"error\":\"full\"}")
                    .answer(403, "{\"errcode\":\"M_FORBIDDEN\"}");
            assertThatThrownBy(() -> Accounts.register(homeserver.client(""), "bob", "word", ""))
                    .isNotInstanceOf(MatrixClient.Unsettled.class)
                    .hasMessageContaining("registering bob answered 503 M_UNKNOWN: full");
        }
    }

    /** Harm guarded: a rate limit is pressed further by a sign-in that can tell nothing. */
    @Test
    void aRateLimitedRegistrationIsNotLookedUp() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(429, "{\"errcode\":\"M_LIMIT_EXCEEDED\"}", 2);
            assertThatThrownBy(() -> Accounts.register(homeserver.client(""), "bob", "word", ""))
                    .hasMessageContaining("to wait 2 s");
            assertThat(homeserver.requests()).hasSize(1);
        }
    }

    /** Harm guarded: a token that was to end stays valid, and the verb says it ended. */
    @Test
    void sessionsCountAsEndedOnlyWhenTheHomeserverKnowsTheTokenNoMore() throws Exception {
        final String session = "{\"user_id\":\"@bob:x\",\"access_token\":\"syt_token\"}";
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, session)
                    .answer(503, "{}")
                    .answer(401, "{\"errcode\":\"M_UNKNOWN_TOKEN\"}");
            Accounts.logoutAll(homeserver.client(""), "bob", "word");

            homeserver
                    .answer(200, session)
                    .answer(503, "{}")
                    .answer(200, "{\"user_id\":\"@bob:x\"}");
            assertThatThrownBy(() -> Accounts.logoutAll(homeserver.client(""), "bob", "word"))
                    .hasMessageContaining("/logout/all answered 503");
        }
    }

    /** Harm guarded: the only password of an account the homeserver is still making is lost. */
    @Test
    void anUnansweredRegistrationStaysOpenAndShowsNoPassword() throws Exception {
        final java.util.List<String> told = new java.util.ArrayList<>();
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            FailedTries.use(told::add);
            homeserver
                    .answer(401, CHALLENGE)
                    .drop()
                    .answer(503, "{\"errcode\":\"M_X\",\"error\":\"no derived-word\"}")
                    .answer(403, "{\"errcode\":\"M_FORBIDDEN\",\"error\":\"no derived-word\"}");
            assertThatThrownBy(
                            () ->
                                    Accounts.register(
                                            homeserver.client(""), "bob", "derived-word", ""))
                    .isInstanceOf(MatrixClient.Unsettled.class)
                    .hasMessageContaining("looking it up")
                    .hasMessageNotContaining("derived-word");
            assertThat(told).hasSize(1).noneMatch(line -> line.contains("derived-word"));
        }
    }
}
