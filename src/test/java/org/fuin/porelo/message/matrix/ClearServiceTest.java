package org.fuin.porelo.message.matrix;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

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
            final String unknown = "{\"errcode\":\"M_UNKNOWN_TOKEN\",\"error\":\"unknown\"}";
            homeserver
                    .answer(401, unknown)
                    .answer(401, unknown)
                    .answer(200, "{\"available\":true}");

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

    /** Harm guarded: an expelled login's host can never be given back. */
    @Test
    void clearOfAnExpelledLoginEnds() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final String expelled =
                    "{\"errcode\":\"" + GateService.EXPELLED + "\",\"login\":\"hosta\"}";
            homeserver.answer(403, expelled).answer(403, expelled);

            org.assertj.core.api.Assertions.assertThat(
                            out(
                                    gate(homeserver.url()),
                                    loginAccount(),
                                    "clear",
                                    "--project",
                                    "demo",
                                    "--login",
                                    "hosta"))
                    .contains("the homeserver had let this login go already");
        }
    }

    /**
     * Harm guarded: clear says a login is gone, and the tokens of its tasks and relays stay valid
     * for good.
     */
    @ParameterizedTest
    @CsvSource({"429, M_LIMIT_EXCEEDED, 75", "403, M_FORBIDDEN, 78"})
    void clearThatCannotSignTheLoginInFails(final int status, final String errcode, final int exit)
            throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final String unknown = "{\"errcode\":\"M_UNKNOWN_TOKEN\",\"error\":\"unknown\"}";
            homeserver
                    .answer(401, unknown)
                    .answer(401, unknown)
                    .answer(400, "{\"errcode\":\"M_USER_IN_USE\"}")
                    .answer(status, "{\"errcode\":\"" + errcode + "\"}");

            org.assertj.core.api.Assertions.assertThat(
                            reason(
                                    gate(homeserver.url()),
                                    loginAccount(),
                                    "clear",
                                    "--project",
                                    "demo",
                                    "--login",
                                    "hosta"))
                    .startsWith(exit + " ")
                    .contains(errcode);
        }
    }

    private static final String UNKNOWN = "{\"errcode\":\"M_UNKNOWN_TOKEN\",\"error\":\"unknown\"}";

    private String clearing(final FakeHomeserver homeserver) {
        return reason(
                gate(homeserver.url()),
                loginAccount(),
                "clear",
                "--project",
                "demo",
                "--login",
                "hosta");
    }

    /** Harm guarded: another login's expulsion passes for this one's, whose tokens all work. */
    @Test
    void anotherLoginsExpulsionIsNotThisOnes() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final String expelled =
                    "{\"errcode\":\"" + GateService.EXPELLED + "\",\"login\":\"bob\"}";
            homeserver.answer(403, expelled).answer(403, expelled);

            org.assertj.core.api.Assertions.assertThat(clearing(homeserver))
                    .startsWith(Exit.CONFIG + " ")
                    .contains("hosta");
        }
    }

    /**
     * Harm guarded: clear ends 0 while the token of a relay it could not take out goes on working,
     * and Porelo forgets the account.
     */
    @Test
    void anAccountThatCannotBeTakenOutFailsTheClearByName() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final String relay = "@porelo-relay-demo+plan.hosta:example.org";
            homeserver
                    .answer(200, "{\"user_id\":\"@porelo.hosta:example.org\"}")
                    .answer(200, "{\"joined_rooms\":[\"!r:x\"]}")
                    .answer(200, "{\"alias\":\"#porelo-demo+plan:example.org\"}")
                    .answer(200, "{\"joined_rooms\":[\"!r:x\"]}")
                    .answer(
                            200,
                            "{\"chunk\":[{\"state_key\":\""
                                    + relay
                                    + "\",\"content\":{\"membership\":\"join\"}}]}")
                    .answer(403, "{\"errcode\":\"M_FORBIDDEN\"}");

            org.assertj.core.api.Assertions.assertThat(clearing(homeserver))
                    .startsWith(Exit.CONFIG + " ")
                    .contains(relay);
        }
    }

    /**
     * Harm guarded: the session clear makes for the login outlives it, or ends those another
     * project's setup has just made for the same account.
     */
    @ParameterizedTest
    @ValueSource(ints = {200, 403})
    void theSessionMadeForTheLoginIsEndedAndNoOther(final int rooms) throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(401, UNKNOWN)
                    .answer(401, UNKNOWN)
                    .answer(400, "{\"errcode\":\"M_USER_IN_USE\"}")
                    .answer(
                            200,
                            "{\"user_id\":\"@porelo.hosta:example.org\",\"access_token\":\"new\"}")
                    .answer(rooms, "{\"joined_rooms\":[]}")
                    .answer(200, "{}");

            if (rooms == 200) {
                out(
                        gate(homeserver.url()),
                        loginAccount(),
                        "clear",
                        "--project",
                        "demo",
                        "--login",
                        "hosta");
            } else {
                clearing(homeserver);
            }

            org.assertj.core.api.Assertions.assertThat(homeserver.requests())
                    .extracting(FakeHomeserver.Request::rawPath)
                    .endsWith(
                            "/_matrix/client/v3/login",
                            "/_matrix/client/v3/joined_rooms",
                            "/_matrix/client/v3/logout");
            org.assertj.core.api.Assertions.assertThat(
                            homeserver.requests().getLast().authorization())
                    .isEqualTo("Bearer new");
            org.assertj.core.api.Assertions.assertThat(homeserver.requests().get(3).body())
                    .as("a device of its own")
                    .doesNotContain("device_id");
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
