package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

/** The {@code enroll} verb's use case, called on its service with no stdin or stdout. */
class EnrollServiceTest {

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

    /** Harm guarded: a person's or the machinery's account is enrolled, and so given a token. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"alice", "porelo", "porelo-relay-demo", "porelo-demo-t."})
    @org.junit.jupiter.api.DisplayName(
            "enroll refuses a name that is no task of the project, asking nothing")
    void enrollRefusesANameThatIsNoTask(final String name) {
        assertThat(reason("{}", account(), "enroll", "--project", "demo", "--task", name))
                .startsWith(Exit.CONFIG + " '" + name + "' is not a task name of project demo");
    }

    /**
     * Harm guarded: a verb with no conversation sends the token Porelo kept to the machine's gate,
     * where only a conversation has rooms.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"http://gate.localhost:1", "unix:/run/gate-sample/client.sock"})
    @org.junit.jupiter.api.DisplayName(
            "enroll with no conversation where the kept homeserver is the gate ends 78")
    void enrollOnAKeptGateNeedsAConversation(final String kept) {
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put(Config.HOMESERVER, kept);
        env.put(Config.ADMIN_TOKEN, "admin-token");

        assertThat(reason("{}", env, "enroll", "--project", "demo", "--task", "porelo-demo-t"))
                .startsWith(Exit.CONFIG + " ")
                .contains("serves only a conversation");
    }
}
