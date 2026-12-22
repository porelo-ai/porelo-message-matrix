package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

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
    @DisplayName("Every refusal of a draft comes back at once, in the order of the keys")
    void everyFindingComesBackAtOnce() {
        final SettingsService.Answer answer =
                check("{\"zeta\":1,\"alpha\":2,\"tls_verify\":false,\"room\":\"#p:x\"}", false);
        assertThat(answer.refused())
                .containsExactly(
                        "'alpha' is not a setting this transport knows",
                        "'room' is not a setting this transport knows",
                        "'tls_verify' is not a setting this transport knows",
                        "'zeta' is not a setting this transport knows");
        assertThat(answer.warnings()).isEmpty();
    }

    /** Harm guarded: a draft naming a homeserver outside the machine's gate passes. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "https://matrix.example.org",
                "https://host-a.localhost",
                "http://127.0.0.1:8008",
                "http://matrix.example.org"
            })
    @DisplayName("A homeserver that is not this machine's behind its gate is refused")
    void anyOtherHomeserverIsRefused(final String homeserver) {
        final SettingsService.Answer answer =
                check("{\"homeserver\":\"" + homeserver + "\"}", false);

        assertThat(answer.refused()).as(homeserver).hasSize(1);
        assertThat(answer.instance()).as("a refused draft names no server").isNull();
    }

    /** Harm guarded: an offline project's draft passes with a homeserver that is no loopback. */
    @Test
    @DisplayName("An offline project's socket is refused, a gate under .localhost is not")
    void anOfflineProjectReachesOnlyLoopback() {
        final String socket = "{\"homeserver\":\"unix:/run/porelo-matrix/client.sock\"}";
        assertThat(check(socket, true).refused())
                .containsExactly(
                        "the project may reach only this machine's loopback, and its homeserver is"
                                + " unix:/run/porelo-matrix/client.sock");
        assertThat(check(socket, false).refused()).isEmpty();
        assertThat(check("{\"homeserver\":\"http://host-a.localhost:8008\"}", true).refused())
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

    /**
     * Harm guarded: Porelo keeps one account per server by this value, so two servers with one
     * value hand one server's provisioning token to the other's setup, and one server with two
     * values sets up a second provisioning account where the first already holds the name.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "http://Host-A.localhost, http://host-a.localhost:80/",
        "http://host-a.localhost:80/, http://host-a.localhost:80/",
        "http://host-a.localhost:8008, http://host-a.localhost:8008/",
        "unix:/run/porelo-matrix/client.sock, own",
        "unix:/run/other/client.sock, unix:/run/other/client.sock"
    })
    @DisplayName("Every accepted homeserver names its server, one value for one server")
    void everyAcceptedHomeserverNamesItsServer(final String homeserver, final String instance) {
        final SettingsService.Answer answer =
                check("{\"homeserver\":\"" + homeserver + "\"}", false);

        assertThat(answer.refused()).as("the draft is fine").isEmpty();
        assertThat(answer.instance()).as("the server %s points at", homeserver).isEqualTo(instance);
    }

    /**
     * Harm guarded: Porelo finds an account's secrets by this value, so another name for the
     * machine's homeserver leaves every account kept under {@code own} refused by it; or a refused
     * draft is given an account at all.
     */
    @Test
    @DisplayName("The machine's homeserver keeps the name own, and a refused draft has none")
    void noHomeserverNamedIsTheMachinesGate() {
        assertThat(check("{}", false).instance()).as("no homeserver named").isEqualTo("own");
        assertThat(check("{}", true).instance())
                .as("an offline project, which the gate's socket does not serve")
                .isNull();
        assertThat(check("{\"zeta\":1}", false).instance()).as("an unknown key").isNull();
        assertThat(
                        check("{\"homeserver\":\"unix:/run/porelo-matrix/client.sock\"}", true)
                                .instance())
                .as("refused for an offline project")
                .isNull();
    }

    /**
     * Harm guarded: a long address is cut to a value Porelo refuses, or two long addresses that
     * differ only past the cut share one kept account.
     */
    @Test
    @DisplayName("A server named by more than 128 characters is named by its digest")
    void aLongServerNameIsNamedByItsDigest() {
        final String base = "a".repeat(60) + "." + "b".repeat(60) + ".localhost";
        final String one = instanceOf("http://one." + base);
        final String other = instanceOf("http://two." + base);
        final String same = instanceOf("http://ONE." + base.toUpperCase(java.util.Locale.ROOT));

        assertThat(one).as("a digest, short enough").matches("sha256:[0-9a-f]{64}");
        assertThat(other).as("another name, another server").isNotEqualTo(one);
        assertThat(same).as("the same server in other case").isEqualTo(one);
    }

    private static String instanceOf(final String homeserver) {
        final SettingsService.Answer answer =
                check("{\"homeserver\":\"" + homeserver + "\"}", false);
        assertThat(answer.refused()).as("%s is accepted", homeserver).isEmpty();
        return String.valueOf(answer.instance());
    }

    /** Harm guarded: porelod holds, or refuses, a feature a conversation does not use, or none. */
    @ParameterizedTest
    @CsvSource({
        "unix:/run/porelo-matrix/client.sock, matrix",
        "unix:/run/other/client.sock, ",
        "http://host-a.localhost:8008, "
    })
    @DisplayName(
            "Only a conversation on the installation's homeserver behind its gate names the feature"
                    + " porelod holds for it")
    void onlyTheInstallationsGateNamesTheFeature(final String homeserver, final String feature) {
        final SettingsService.Answer answer =
                check("{\"homeserver\":\"" + homeserver + "\"}", false);

        assertThat(answer.refused()).isEmpty();
        assertThat(answer.feature()).as("the feature for %s", homeserver).isEqualTo(feature);
        assertThat(check("{}", false).feature())
                .as("no homeserver named, which is the installation's behind its gate")
                .isEqualTo("matrix");
    }
}
