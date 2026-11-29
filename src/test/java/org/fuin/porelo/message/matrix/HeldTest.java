package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** What Porelo kept, as a lifecycle verb is handed it. */
class HeldTest {

    /** Harm guarded: a kept secret, or a homeserver URL carrying one, reaches a log line. */
    @Test
    @DisplayName("Held's text names no secret and no homeserver, only whether each is there")
    void itsTextNamesNoSecret() {
        final Held held =
                Held.from(
                        Map.of(
                                Config.HOMESERVER, "https://user:pass-word@matrix.example.org",
                                Config.ADMIN_TOKEN, "admin-secret",
                                Config.ACCESS_TOKEN, "access-secret",
                                Config.REGISTRATION_TOKEN, "registration-secret",
                                Config.MACHINE_SECRET, " "));
        assertThat(held.toString())
                .doesNotContain("pass-word", "admin-secret", "access-secret", "registration-secret")
                .contains("homeserver=set", "machineSecret=blank", "login=null");
    }

    /** Harm guarded: a blank value Porelo kept is taken as absent, or the other way round. */
    @Test
    @DisplayName("Held keeps each value as it came, blank as blank and absent as null")
    void eachValueIsKeptAsItCame() {
        final Held held = Held.from(Map.of(Config.LOGIN, "hosta", Config.ADMIN_TOKEN, ""));
        assertThat(held.login()).isEqualTo("hosta");
        assertThat(held.adminToken()).isEmpty();
        assertThat(held.homeserver()).isNull();
        assertThat(held.get(Config.ADMIN_TOKEN)).isEmpty();
    }
}
