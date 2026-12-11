package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An account the lifecycle verbs make or take back for a project. Harm guarded: a later caller that
 * hands {@code account} a person's or the administrator's name resets that account's password and
 * logs everyone holding it out.
 */
class ProjectAccountsTest {

    private static final String ADMIN_ID = "@" + Administrator.ADMIN + ":example.org";

    @ParameterizedTest
    @ValueSource(
            strings = {
                Administrator.ADMIN,
                Administrator.ADMIN + ".hosta",
                "alice",
                "porelo-other-t",
                "porelo-relay-other",
                "porelo-demo-t."
            })
    @DisplayName("An account that is no task or relay of the project is refused, asking nothing")
    void anAccountThatIsNoTaskOrRelayIsRefusedAskingNothing(final String localpart)
            throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            assertThatThrownBy(
                            () ->
                                    ProjectAccounts.account(
                                            homeserver.client(""),
                                            homeserver.client("admin-token"),
                                            ADMIN_ID,
                                            "demo",
                                            localpart,
                                            null,
                                            ""))
                    .as("an account for %s in project demo", localpart)
                    .isInstanceOf(Failure.class)
                    .hasMessageContaining("@" + localpart + ":example.org");
            assertThat(homeserver.requests())
                    .as("requests that reached the homeserver for %s", localpart)
                    .isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"porelo-demo-t", "porelo-relay-demo"})
    @DisplayName("A task or the relay of the project is taken with the token Porelo holds")
    void aTaskOrTheRelayOfTheProjectIsTaken(final String localpart) throws Exception {
        final String id = "@" + localpart + ":example.org";
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"user_id\":\"" + id + "\"}");

            final Accounts.Session session =
                    ProjectAccounts.account(
                            homeserver.client(""),
                            homeserver.client("admin-token"),
                            ADMIN_ID,
                            "demo",
                            localpart,
                            "held-token",
                            "");

            assertThat(session.userId()).as("the account taken").isEqualTo(id);
            assertThat(homeserver.requests())
                    .as("what was asked of the homeserver")
                    .extracting(FakeHomeserver.Request::rawPath)
                    .containsExactly("/_matrix/client/v3/account/whoami");
        }
    }

    @Test
    @DisplayName("The administrator's own id is refused whatever its localpart, asking nothing")
    void theAdministratorsOwnIdIsRefused() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            assertThatThrownBy(
                            () ->
                                    ProjectAccounts.account(
                                            homeserver.client(""),
                                            homeserver.client("admin-token"),
                                            "@porelo-relay-demo:example.org",
                                            "demo",
                                            "porelo-relay-demo",
                                            null,
                                            ""))
                    .as("an account whose id is the administrator's")
                    .isInstanceOf(Failure.class);
            assertThat(homeserver.requests()).as("requests that reached the homeserver").isEmpty();
        }
    }
}
