package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Harm guarded: a login whose account Porelo cannot sign in to is told to try again for ever, or a
 * homeserver that is only busy is told as a lost account.
 */
class ProjectAccountsTest {

    /** What taking back an account that exists ends with, its sign-in answered this way. */
    private static Failure signInAnswered(final int status, final String errcode) throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(400, "{\"errcode\":\"M_USER_IN_USE\"}");
            homeserver.answer(status, "{\"errcode\":\"" + errcode + "\"}");
            return catchThrowableOfType(
                    Failure.class,
                    () ->
                            ProjectAccounts.derivedAccount(
                                    homeserver.client(""), "porelo.bob", "secret", null));
        }
    }

    @Test
    void anAccountWithAnotherPasswordIsSaidSo() throws Exception {
        final Failure refused = signInAnswered(403, "M_FORBIDDEN");

        assertThat(refused.exitCode()).as("trying again helps nobody").isEqualTo(Exit.CONFIG);
        assertThat(refused).as("what is wrong").hasMessageContaining("with another password");
    }

    @Test
    void aHomeserverThatFailsIsTriedAgain() throws Exception {
        assertThat(signInAnswered(500, "M_UNKNOWN").exitCode())
                .as("the homeserver's own fault")
                .isEqualTo(Exit.TEMPORARY);
    }

    /** Harm guarded: a homeserver that is briefly busy costs an account every session it has. */
    @ParameterizedTest
    @CsvSource({
        "503,M_UNKNOWN,75",
        "429,M_LIMIT_EXCEEDED,75",
        "401,M_MISSING_TOKEN,77",
        "403,M_FORBIDDEN,77",
        "404,M_X,76"
    })
    void aKeptTokenTheHomeserverDoesNotCallUnknownKeepsEverySession(
            final int status, final String errcode, final int exit) throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            for (int tries = status >= 500 ? 4 : 1; tries > 0; tries--) {
                homeserver.answer(status, "{\"errcode\":\"" + errcode + "\"}");
            }
            queueTakingBack(homeserver);

            final Failure refused =
                    catchThrowableOfType(Failure.class, () -> derivedWithKeptToken(homeserver));

            assertThat(paths(homeserver))
                    .as("nothing is signed in or out")
                    .containsOnly("/_matrix/client/v3/account/whoami");
            assertThat(refused.exitCode()).as("how the verb ends").isEqualTo(exit);
            assertThat(refused)
                    .as("the homeserver's answer")
                    .hasMessageContaining(status + " " + errcode);
        }
    }

    @Test
    void aKeptTokenTheHomeserverCallsUnknownIsLostAndTheAccountTakenBack() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(401, "{\"errcode\":\"M_UNKNOWN_TOKEN\"}");
            queueTakingBack(homeserver);

            assertThat(derivedWithKeptToken(homeserver).accessToken())
                    .as("the new session's token")
                    .isEqualTo("new");
            assertThat(paths(homeserver))
                    .as("one sign-in, and every other device's session ended")
                    .endsWith(
                            "/_matrix/client/v3/login",
                            "/_matrix/client/v3/devices",
                            "/_matrix/client/v3/delete_devices",
                            "/_matrix/client/v3/delete_devices");
            assertThat(homeserver.requests().getLast().body())
                    .as("only the others, with the password and the challenge's session")
                    .contains("[\"OLD\"]", "\"session\":\"s\"", "m.login.password");
        }
    }

    private static Accounts.Session derivedWithKeptToken(final FakeHomeserver homeserver)
            throws Failure {
        return ProjectAccounts.derivedAccount(
                homeserver.client(""), "porelo.bob", "secret", "syt_kept");
    }

    /** The name is taken, a login, and another device deleted with the password. */
    private static void queueTakingBack(final FakeHomeserver homeserver) {
        homeserver
                .answer(400, "{\"errcode\":\"M_USER_IN_USE\"}")
                .answer(200, "{\"user_id\":\"@porelo.bob:h\",\"access_token\":\"new\"}")
                .answer(200, "{\"devices\":[{\"device_id\":\"PORELO\"},{\"device_id\":\"OLD\"}]}")
                .answer(401, "{\"session\":\"s\",\"flows\":[{\"stages\":[\"m.login.password\"]}]}")
                .answer(200, "{}");
    }

    private static List<String> paths(final FakeHomeserver homeserver) {
        return homeserver.requests().stream().map(FakeHomeserver.Request::rawPath).toList();
    }

    /** Harm guarded: a token the homeserver echoes reaches a person's terminal. */
    @Test
    void aRefusalOfTheKeptTokenNeverShowsIt() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            for (int tries = 0; tries < 4; tries++) {
                homeserver.answer(
                        503, "{\"errcode\":\"M_UNKNOWN\",\"error\":\"busy with syt_kept\"}", 4);
            }
            assertThatThrownBy(() -> derivedWithKeptToken(homeserver))
                    .hasMessageContaining("503 M_UNKNOWN: busy with ***, to wait 4 s");
        }
    }

    /** Harm guarded: a person is told what the gate refused, and not what it said. */
    @Test
    void aRefusalOfTheGateToOpenAConversationSaysWhatItSaid() throws Exception {
        for (final int status : List.of(403, 404, 502)) {
            try (FakeHomeserver gate = new FakeHomeserver()) {
                gate.answer(status, "{\"errcode\":\"M_X\",\"error\":\"its words\"}", 3);
                assertThatThrownBy(
                                () ->
                                        ConversationService.gate(
                                                gate.client("t0ken"),
                                                "open",
                                                new Conversation("demo", "plan")))
                        .hasMessageContaining(status + " M_X: its words, to wait 3 s");
            }
        }
    }
}
