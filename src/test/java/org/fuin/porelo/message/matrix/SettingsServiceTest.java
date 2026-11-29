package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The {@code settings} verb's check, called with the draft's bytes and no stdin or stdout. */
class SettingsServiceTest {

    private static SettingsService.Answer check(final String draft, final boolean loopbackOnly) {
        return new SettingsService()
                .check(
                        new SettingsService.Request(
                                draft.getBytes(StandardCharsets.UTF_8), loopbackOnly));
    }

    /** Harm guarded: an editor shows a draft as fine that setup then refuses. */
    @Test
    @DisplayName(
            "Every refusal and warning of a draft comes back at once, in the order of the keys")
    void everyFindingComesBackAtOnce() {
        final SettingsService.Answer answer =
                check("{\"zeta\":1,\"alpha\":2,\"tls_verify\":false}", false);
        assertThat(answer.refused())
                .containsExactly(
                        "'alpha' is not a setting this transport knows",
                        "'zeta' is not a setting this transport knows");
        assertThat(answer.warnings())
                .containsExactly(
                        "tls_verify off checks no certificate: for development only, not recommended");
    }

    /** Harm guarded: an offline project's draft passes with a homeserver elsewhere. */
    @Test
    @DisplayName("An offline project's homeserver elsewhere is refused, a loopback one is not")
    void anOfflineProjectReachesOnlyLoopback() {
        final String elsewhere =
                "{\"homeserver\":\"https://matrix.example.org\",\"room\":\"#p:example.org\"}";
        assertThat(check(elsewhere, true).refused())
                .containsExactly(
                        "the project may reach only this machine's loopback, and its homeserver is"
                                + " https://matrix.example.org");
        assertThat(check(elsewhere, false).refused()).isEmpty();
        assertThat(
                        check(
                                        "{\"homeserver\":\"http://127.0.0.1:8008\",\"room\":\"#p:example.org\"}",
                                        true)
                                .refused())
                .isEmpty();
    }

    /** Harm guarded: a draft that is no JSON object ends the check instead of being said. */
    @Test
    @DisplayName("A draft that is no JSON object is refused as such, and an empty one is fine")
    void aDraftThatIsNoObjectIsRefused() {
        assertThat(check("[1]", false).refused())
                .containsExactly("the settings are not a JSON object");
        assertThat(check("{", false).refused())
                .singleElement()
                .asString()
                .startsWith("the settings are not JSON: ");
        assertThat(check("", false).refused()).isEmpty();
        assertThat(check("", false).warnings()).isEmpty();
    }
}
