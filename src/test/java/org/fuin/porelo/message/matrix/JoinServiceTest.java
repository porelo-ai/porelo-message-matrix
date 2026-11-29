package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** The {@code join} verb's use case, called on its service with no stdin or stdout. */
class JoinServiceTest {

    @org.junit.jupiter.api.io.TempDir private java.nio.file.Path dir;

    private Map<String, String> account() {
        return Map.of("HOME", dir.toString(), "XDG_CONFIG_HOME", dir.resolve("config").toString());
    }

    /** What the verb's service answers, written as the entry point prints it. */
    private String out(final String settings, final Map<String, String> env, final String... args)
            throws Failure {
        return LifecycleServices.out(settings, env, new PodmanUnit(Map.of()), args);
    }

    /** The reason a person reads, so a refusal is told from another that answers the same code. */
    private String reason(
            final String settings, final Map<String, String> env, final String... args) {
        try {
            LifecycleServices.out(settings, env, new PodmanUnit(Map.of()), args);
            return "";
        } catch (final Failure failure) {
            return failure.exitCode() + " " + failure.getMessage();
        }
    }

    private int exit(final String settings, final Map<String, String> env, final String... args) {
        try {
            LifecycleServices.out(settings, env, new PodmanUnit(Map.of()), args);
            return Exit.OK;
        } catch (final Failure failure) {
            return failure.exitCode();
        }
    }

    private Map<String, String> centralAccount() {
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put(Config.MACHINE_SECRET, "machine-secret");
        env.put(Config.ADMIN_TOKEN, "admin-token");
        env.put("PORELO_MATRIX_LOGIN", "hosta");
        return env;
    }

    private static String central(final String url) {
        return "{\"homeserver\":\"" + url + "\",\"room\":\"!room:example.org\"}";
    }

    /** Harm guarded: a person is made, or taken out, under a name the machinery's accounts use. */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "join refuses a person named as the machinery's accounts are")
    void joinRefusesAMachineryName() {
        assertThat(reason("{}", account(), "join", "--project", "demo", "--person", "porelo-x"))
                .startsWith(Exit.USAGE + " a person's name must not begin with 'porelo'");
    }

    /** Harm guarded: people on a homeserver elsewhere are managed by this transport. */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "join on a central homeserver leaves people to the homeserver")
    void joinLeavesCentralPeopleAlone() {
        assertThat(
                        reason(
                                central("https://matrix.example.org"),
                                centralAccount(),
                                "join",
                                "--project",
                                "demo",
                                "--person",
                                "alice"))
                .isEqualTo(Exit.NOT_PERMITTED + " people are managed at the homeserver itself");
    }
}
