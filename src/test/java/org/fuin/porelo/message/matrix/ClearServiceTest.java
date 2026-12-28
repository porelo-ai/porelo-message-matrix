package org.fuin.porelo.message.matrix;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** The {@code clear} verb's use case, called on its service with no stdin or stdout. */
class ClearServiceTest {

    @org.junit.jupiter.api.io.TempDir private java.nio.file.Path dir;

    private Map<String, String> account() {
        return Map.of("HOME", dir.toString(), "XDG_CONFIG_HOME", dir.resolve("config").toString());
    }

    /** What the verb's service answers, written as the entry point prints it. */
    private String out(final String settings, final Map<String, String> env, final String... args)
            throws Failure {
        return LifecycleServices.out(settings, env, args);
    }

    /** The reason a person reads, so a refusal is told from another that answers the same code. */
    private String reason(
            final String settings, final Map<String, String> env, final String... args) {
        try {
            LifecycleServices.out(settings, env, args);
            return "";
        } catch (final Failure failure) {
            return failure.exitCode() + " " + failure.getMessage();
        }
    }

    private int exit(final String settings, final Map<String, String> env, final String... args) {
        try {
            LifecycleServices.out(settings, env, args);
            return Exit.OK;
        } catch (final Failure failure) {
            return failure.exitCode();
        }
    }

    private Map<String, String> loginAccount() {
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put(Config.MACHINE_SECRET, "machine-secret");
        env.put(Config.ADMIN_TOKEN, "admin-token");
        env.put("PORELO_MATRIX_LOGIN", "hosta");
        return env;
    }

    /** Settings naming the fake homeserver as the machine's gate under {@code .localhost}. */
    private static String gate(final String url) {
        return "{\"homeserver\":\"" + url.replace("127.0.0.1", "gate.localhost") + "\"}";
    }

    /**
     * Harm guarded: a host whose machine the homeserver let go (expelled, or the homeserver reset)
     * can never clear, so its give-back stops on a refusal nobody can act on.
     */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "clear of the conversations on a gate that no longer knows the machine's token ends 0")
    void clearAfterTheHomeserverLetTheMachineGo() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(401, "{\"errcode\":\"M_UNKNOWN_TOKEN\",\"error\":\"unknown\"}");

            org.assertj.core.api.Assertions.assertThat(
                            out(
                                    gate(homeserver.url()),
                                    loginAccount(),
                                    "clear",
                                    "--project",
                                    "demo",
                                    "--login",
                                    "hosta"))
                    .as("nothing is left on the homeserver to clear, and it says so")
                    .contains("the homeserver had let this login go already");
        }
    }

    /**
     * Harm guarded: a homeserver briefly away is reported as a token that is not valid, so the
     * person looks for a fault in the setup that is not there, and nothing is tried again.
     */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "clear of the conversations on a gate that cannot be reached ends 75, saying so")
    void clearWhileTheHomeserverIsNotReached() throws Exception {
        final String url;
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            url = homeserver.url();
        }

        org.assertj.core.api.Assertions.assertThat(
                        reason(
                                gate(url),
                                loginAccount(),
                                "clear",
                                "--project",
                                "demo",
                                "--login",
                                "hosta"))
                .as("a homeserver not reached is temporary")
                .startsWith(Exit.TEMPORARY + " ")
                .contains("not reachable");
    }

    /**
     * Harm guarded: a homeserver that goes away while clear works through the room ends 0, so the
     * host is given back with accounts a later clear would have taken out.
     */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "clear of the conversations on a gate that fails busy midway ends 75, not 0")
    void clearThatFailsBusyMidwayIsTemporary() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"user_id\":\"@porelo.hosta:example.org\"}");
            homeserver.answer(503, "{\"errcode\":\"M_UNKNOWN\",\"error\":\"busy\"}");
            homeserver.answer(503, "{\"errcode\":\"M_UNKNOWN\",\"error\":\"busy\"}");

            org.assertj.core.api.Assertions.assertThat(
                            exit(
                                    gate(homeserver.url()),
                                    loginAccount(),
                                    "clear",
                                    "--project",
                                    "demo",
                                    "--login",
                                    "hosta"))
                    .as("busy is temporary, worth trying again")
                    .isEqualTo(Exit.TEMPORARY);
        }
    }

    /**
     * Harm guarded: clear with no project takes away a homeserver whole, its volume and the rooms
     * of every account on it.
     */
    @Test
    @org.junit.jupiter.api.DisplayName("clear with no project is a usage error, removing nothing")
    void clearNeedsAProject() {
        org.assertj.core.api.Assertions.assertThat(reason("{}", account(), "clear"))
                .startsWith(Exit.USAGE + " usage: clear --project <project>");
    }

    /**
     * Harm guarded: a project Porelo kept nothing for makes clear fail, so a host is never given
     * back.
     */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "clear of a project setup never ran for ends 0, saying nothing was made")
    void clearBeforeSetupSaysNothingWasMade() throws Failure {
        org.assertj.core.api.Assertions.assertThat(
                        out("{}", account(), "clear", "--project", "demo"))
                .contains("the project's conversations")
                .contains("Porelo passed no secrets from setup, so none were made");
    }

    /** Harm guarded: a host whose first setup broke off can never give the project back. */
    @Test
    void clearAfterASetupThatNeverLearnedItsAccountEnds() throws Exception {
        final Map<String, String> env = loginAccount();
        env.remove(Config.ADMIN_TOKEN);
        org.assertj.core.api.Assertions.assertThat(
                        out(
                                gate("http://127.0.0.1:1"),
                                env,
                                "clear",
                                "--project",
                                "demo",
                                "--login",
                                "hosta"))
                .contains("setup ended before the login's account was known");
    }
}
