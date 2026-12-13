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

    /**
     * Harm guarded: a person's registration token is lent to another server than the one the
     * transport reaches, or lent to a host's gate, which needs none.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
            nullValues = "-",
            value = {
                "https://Matrix.Example.org, https://matrix.example.org/, https://matrix.example.org/",
                "https://matrix.example.org:8448/, https://matrix.example.org/,"
                        + " https://matrix.example.org/",
                "http://127.0.0.1:8008, http://127.0.0.1:8008/, http://127.0.0.1:8008/",
                "http://localhost, http://localhost:80/, http://localhost:80/",
                "http://[::1]:8008, http://[::1]:8008/, http://[::1]:8008/",
                "https://host-a.localhost, -, https://host-a.localhost/",
                "http://host-a.localhost:8008, -, -",
                "unix:/run/porelo-matrix/client.sock, -, -"
            })
    @DisplayName("A homeserver names the instance a token is lent from, and a person's own")
    void aHomeserverNamesItsInstances(
            final String homeserver, final String lent, final String person) {
        final SettingsService.Answer answer =
                check("{\"homeserver\":\"" + homeserver + "\",\"room\":\"#p:example.org\"}", false);

        assertThat(answer.refused()).as("the draft is fine").isEmpty();
        assertThat(answer.lent()).as("the registration token's instance").isEqualTo(lent);
        assertThat(answer.person()).as("a person's own credential's instance").isEqualTo(person);
    }

    /** Harm guarded: a token is lent on the strength of a draft setup would refuse. */
    @Test
    @DisplayName("A refused draft and one on the account's own homeserver name no instance")
    void noInstanceWithoutAnAcceptedHomeserver() {
        final SettingsService.Answer refused =
                check(
                        "{\"homeserver\":\"https://matrix.example.org\",\"room\":\"#p:example.org\","
                                + "\"zeta\":1}",
                        false);
        final SettingsService.Answer offline =
                check(
                        "{\"homeserver\":\"https://matrix.example.org\",\"room\":\"#p:example.org\"}",
                        true);
        final SettingsService.Answer own = check("{}", false);

        assertThat(refused.lent()).as("an unknown key refuses the draft").isNull();
        assertThat(refused.person()).isNull();
        assertThat(offline.lent()).as("refused for an offline project").isNull();
        assertThat(offline.person()).isNull();
        assertThat(own.lent()).as("the account's own homeserver lends nothing").isNull();
        assertThat(own.person()).isNull();
    }

    /**
     * Harm guarded: Porelo keeps one account per server by this value, so two servers with one
     * value hand one server's provisioning token to the other's setup, and one server with two
     * values sets up a second provisioning account where the first already holds the name.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "https://Matrix.Example.org, https://matrix.example.org:443/",
        "https://matrix.example.org:443/, https://matrix.example.org:443/",
        "https://matrix.example.org:8448, https://matrix.example.org:8448/",
        "https://matrix.example.org/base, https://matrix.example.org:443/base",
        "http://127.0.0.1:8008, http://127.0.0.1:8008/",
        "http://localhost, http://localhost:80/",
        "http://[::1]:8008, http://[::1]:8008/",
        "https://[2001:DB8::1], https://[2001:db8::1]:443/",
        "https://host-a.localhost, https://host-a.localhost:443/",
        "unix:/run/porelo-matrix/client.sock, unix:/run/porelo-matrix/client.sock"
    })
    @DisplayName("Every accepted homeserver names its server, one value for one server")
    void everyAcceptedHomeserverNamesItsServer(final String homeserver, final String instance) {
        final SettingsService.Answer answer =
                check("{\"homeserver\":\"" + homeserver + "\",\"room\":\"#p:example.org\"}", false);

        assertThat(answer.refused()).as("the draft is fine").isEmpty();
        assertThat(answer.instance()).as("the server %s points at", homeserver).isEqualTo(instance);
    }

    /**
     * Harm guarded: the account's own homeserver shares its kept account with a host's gate or a
     * server on loopback, or a refused draft is given an account at all.
     */
    @Test
    @DisplayName(
            "The account's own homeserver is a server of its own, and a refused draft has none")
    void theOwnHomeserverIsAServerOfItsOwn() {
        final SettingsService.Answer own = check("{}", false);
        final SettingsService.Answer ownOffline = check("{}", true);
        final SettingsService.Answer refused =
                check(
                        "{\"homeserver\":\"https://matrix.example.org\",\"room\":\"#p:example.org\","
                                + "\"zeta\":1}",
                        false);
        final SettingsService.Answer offline =
                check(
                        "{\"homeserver\":\"https://matrix.example.org\",\"room\":\"#p:example.org\"}",
                        true);

        assertThat(own.instance()).as("the account's own homeserver").isEqualTo("own");
        assertThat(ownOffline.instance()).as("an offline project on its own").isEqualTo("own");
        assertThat(refused.instance()).as("a draft with an unknown key").isNull();
        assertThat(offline.instance()).as("a draft refused for an offline project").isNull();
    }

    /**
     * Harm guarded: a long address is cut to a value Porelo refuses, or two long addresses that
     * differ only past the cut share one kept account.
     */
    @Test
    @DisplayName("A server named by more than 128 characters is named by its digest")
    void aLongServerNameIsNamedByItsDigest() {
        final String base = "a".repeat(60) + "." + "b".repeat(60) + ".example.org";
        final String one = instanceOf("https://" + base + "/one");
        final String other = instanceOf("https://" + base + "/two");
        final String same =
                instanceOf("https://" + base.toUpperCase(java.util.Locale.ROOT) + "/one");

        assertThat(one).as("a digest, short enough").matches("sha256:[0-9a-f]{64}");
        assertThat(other).as("another path, another server").isNotEqualTo(one);
        assertThat(same).as("the same server in other case").isEqualTo(one);
    }

    private static String instanceOf(final String homeserver) {
        final SettingsService.Answer answer =
                check("{\"homeserver\":\"" + homeserver + "\",\"room\":\"#p:example.org\"}", false);
        assertThat(answer.refused()).as("%s is accepted", homeserver).isEmpty();
        return String.valueOf(answer.instance());
    }

    /**
     * Harm guarded: an instance printed in a form a client reads as another host, or Porelo's
     * records as none, so a token is lent where the transport does not connect.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "http://127.0.0.1:70000",
                "http://127.0.0.1:0",
                "https://[fe80::1%25eth0]",
                "https://[2001:db8::1]",
                "https://127.0.0.010",
                "https://host-a.localhost.",
                "https://matrix.example.org."
            })
    @DisplayName("An address of a form no instance takes names no instance")
    void anAddressOfAnotherFormNamesNoInstance(final String homeserver) {
        final SettingsService.Answer answer =
                check("{\"homeserver\":\"" + homeserver + "\",\"room\":\"#p:example.org\"}", false);

        assertThat(answer.lent()).as("no token is lent for %s", homeserver).isNull();
        assertThat(answer.person()).as("no person's credential for %s", homeserver).isNull();
    }

    /** Harm guarded: porelod holds, or refuses, a feature a conversation does not use, or none. */
    @ParameterizedTest
    @CsvSource({
        "unix:/run/porelo-matrix/client.sock, matrix",
        "unix:/run/other/client.sock, ",
        "https://matrix.example.org, ",
        "http://localhost:8008, "
    })
    @DisplayName(
            "Only a conversation on the installation's homeserver behind its gate names the feature"
                    + " porelod holds for it")
    void onlyTheInstallationsGateNamesTheFeature(final String homeserver, final String feature) {
        final SettingsService.Answer answer =
                check("{\"homeserver\":\"" + homeserver + "\",\"room\":\"#p:example.org\"}", false);

        assertThat(answer.refused()).isEmpty();
        assertThat(answer.feature()).as("the feature for %s", homeserver).isEqualTo(feature);
        assertThat(check("{}", false).feature()).as("the account's own homeserver").isNull();
    }
}
