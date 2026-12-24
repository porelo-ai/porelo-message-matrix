package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.junit.jupiter.api.Test;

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
}
