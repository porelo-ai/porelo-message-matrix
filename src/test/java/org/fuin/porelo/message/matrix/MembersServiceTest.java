package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The {@code members} verb's use case, called on its service with no stdin or stdout. */
class MembersServiceTest {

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

    private static Unit recording(final List<String> calls) {
        return (Unit)
                java.lang.reflect.Proxy.newProxyInstance(
                        Unit.class.getClassLoader(),
                        new Class<?>[] {Unit.class},
                        (proxy, method, args) -> {
                            calls.add(method.getName());
                            final Class<?> type = method.getReturnType();
                            if (type == boolean.class) {
                                return false;
                            }
                            if (type == String.class) {
                                return "";
                            }
                            return type == List.class ? List.of() : null;
                        });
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

    private Map<String, String> ownAccount(final FakeHomeserver homeserver) {
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put(Config.HOMESERVER, homeserver.url());
        env.put(Config.ADMIN_TOKEN, "admin-token");
        return env;
    }

    private static final String NOT_FOUND = "{\"errcode\":\"M_NOT_FOUND\",\"error\":\"none\"}";

    /** The central room's answers up to its member lists, as members asks them. */
    private static void aClosedCentralRoom(final FakeHomeserver homeserver) {
        homeserver
                .answer(200, "{\"user_id\":\"@porelo.hosta:example.org\"}")
                .answer(200, "{\"joined_rooms\":[\"!room:example.org\"]}")
                .answer(200, "{\"join_rule\":\"invite\"}")
                .answer(200, "{\"guest_access\":\"forbidden\"}");
    }

    private static String member(final String id, final String membership, final String name) {
        return "{\"type\":\"m.room.member\",\"state_key\":\""
                + id
                + "\",\"content\":{\"membership\":\""
                + membership
                + "\",\"displayname\":\""
                + name
                + "\"}}";
    }

    /**
     * Harm guarded: the window says nobody is in a room two people and a task are in, or shows one
     * who left as still in, or a member under a name the room does not show.
     */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "members on a central homeserver lists who is joined or invited, each once, and changes nothing")
    void membersListsTheCentralRoom() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            aClosedCentralRoom(homeserver);
            homeserver
                    .answer(200, "{\"membership\":\"join\"}")
                    .answer(
                            200,
                            "{\"chunk\":["
                                    + member(
                                            "@porelo-demo-pi.hosta:example.org", "join", "Agent Pi")
                                    + ","
                                    + member("@ada:example.org", "join", "Ada\\u0007")
                                    + ","
                                    + member("@porelo-relay-demo.hosta:example.org", "join", "")
                                    + ","
                                    + member(
                                            "@porelo.hosta:example.org",
                                            "join",
                                            "Porelo (administrator)")
                                    + "]}")
                    .answer(
                            200,
                            "{\"chunk\":[" + member("@bea:example.org", "invite", "Bea") + "]}");

            final String answer =
                    out(
                            central(homeserver.url()),
                            centralAccount(),
                            "members",
                            "--project",
                            "demo",
                            "--login",
                            "hosta");

            assertThat(MatrixClient.JSON.readTree(answer))
                    .as("each member with its kind, state and the room's name")
                    .isEqualTo(
                            MatrixClient.JSON.readTree(
                                    "{\"room\":\"!room:example.org\",\"members\":["
                                            + "{\"id\":\"@porelo-demo-pi.hosta:example.org\",\"shown\":\"Agent Pi\","
                                            + "\"state\":\"join\",\"kind\":\"task\",\"task\":\"porelo-demo-pi\",\"login\":\"hosta\"},"
                                            + "{\"id\":\"@ada:example.org\",\"shown\":\"Ada\",\"state\":\"join\",\"kind\":\"person\"},"
                                            + "{\"id\":\"@bea:example.org\",\"shown\":\"Bea\",\"state\":\"invite\",\"kind\":\"person\"},"
                                            + "{\"id\":\"@porelo-relay-demo.hosta:example.org\","
                                            + "\"shown\":\"@porelo-relay-demo.hosta:example.org\",\"state\":\"join\",\"kind\":\"helper\"},"
                                            + "{\"id\":\"@porelo.hosta:example.org\",\"shown\":\"Porelo (administrator)\","
                                            + "\"state\":\"join\",\"kind\":\"helper\"}]}"));
            assertThat(homeserver.requests())
                    .as("both member lists are asked by membership, and nothing is written")
                    .allSatisfy(request -> assertThat(request.method()).isEqualTo("GET"))
                    .anySatisfy(request -> assertThat(request.query()).isEqualTo("membership=join"))
                    .anySatisfy(
                            request -> assertThat(request.query()).isEqualTo("membership=invite"));
        }
    }

    /** Harm guarded: another project's room is answered as this project's. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "404:{\"errcode\":\"M_NOT_FOUND\",\"error\":\"none\"}",
                "200:{\"membership\":\"leave\"}",
                "200:{\"membership\":\"invite\"}"
            })
    @org.junit.jupiter.api.DisplayName(
            "members in a central room the project's relay is not joined to ends 78, naming it")
    void membersRefusesACentralRoomWithoutTheRelay(final String relay) throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            aClosedCentralRoom(homeserver);
            homeserver.answer(
                    Integer.parseInt(relay.substring(0, 3)),
                    relay.substring(relay.indexOf(':') + 1));

            assertThat(
                            reason(
                                    central(homeserver.url()),
                                    centralAccount(),
                                    "members",
                                    "--project",
                                    "demo",
                                    "--login",
                                    "hosta"))
                    .as("not this project's room")
                    .startsWith(Exit.CONFIG + " ")
                    .contains("@porelo-relay-demo.hosta:example.org");
        }
    }

    /**
     * Harm guarded: a login out of the room is shown the members of the moment it left, as if they
     * were in now.
     */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "members in a central room the login is not in answers nobody, asking no list")
    void membersOutOfTheRoomAnswersNobody() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"user_id\":\"@porelo.hosta:example.org\"}")
                    .answer(200, "{\"joined_rooms\":[\"!other:example.org\"]}");

            assertThat(
                            out(
                                    central(homeserver.url()),
                                    centralAccount(),
                                    "members",
                                    "--project",
                                    "demo",
                                    "--login",
                                    "hosta"))
                    .as("an empty list")
                    .isEqualTo("{\"room\":\"!room:example.org\",\"members\":[]}\n");
            assertThat(homeserver.requests())
                    .as("no member list is asked")
                    .noneSatisfy(request -> assertThat(request.rawPath()).endsWith("/members"));
        }
    }

    /** Harm guarded: asking who is in starts a homeserver or makes a room before setup. */
    @Test
    @org.junit.jupiter.api.DisplayName("members before setup answers nobody, asking no homeserver")
    void membersBeforeSetupAnswersNobody() throws Exception {
        final List<String> unitCalls = new java.util.ArrayList<>();
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            for (final String settings : List.of("{}", central(homeserver.url()))) {
                final String printed =
                        LifecycleServices.out(
                                settings,
                                account(),
                                recording(unitCalls),
                                "members",
                                "--project",
                                "demo",
                                "--login",
                                "hosta");
                assertThat(printed)
                        .as("with the settings %s, an empty list", settings)
                        .isEqualTo(
                                "{}".equals(settings)
                                        ? "{\"members\":[]}\n"
                                        : "{\"room\":\"!room:example.org\",\"members\":[]}\n");
            }
            assertThat(homeserver.requests()).as("no homeserver is asked").isEmpty();
        }
        assertThat(unitCalls).as("no homeserver is looked at or started").isEmpty();
    }

    /**
     * Harm guarded: a missing room on the account's own homeserver is made, or ends in an error.
     */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "members on the account's own homeserver with no room answers nobody")
    void membersWithNoRoomOnTheOwnHomeserverAnswersNobody() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"user_id\":\"@porelo:example.org\"}").answer(404, NOT_FOUND);
            final Map<String, String> env = new java.util.HashMap<>(account());
            env.put(Config.HOMESERVER, homeserver.url());
            env.put(Config.ADMIN_TOKEN, "admin-token");

            assertThat(out("{}", env, "members", "--project", "demo"))
                    .as("an empty list under the project's alias")
                    .isEqualTo("{\"room\":\"#porelo-demo:example.org\",\"members\":[]}\n");
            assertThat(homeserver.requests())
                    .as("only read")
                    .allSatisfy(request -> assertThat(request.method()).isEqualTo("GET"));
        }
    }

    /** Harm guarded: a room behind a host's gate, named by its alias, is never found. */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "members in a central room named by its alias reads the room the alias names")
    void membersResolvesACentralAlias() throws Exception {
        final String settings = "{\"homeserver\":\"%s\",\"room\":\"#porelo-demo:example.org\"}";
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"user_id\":\"@porelo.hosta:example.org\"}")
                    .answer(200, "{\"room_id\":\"!room:example.org\"}")
                    .answer(200, "{\"joined_rooms\":[\"!room:example.org\"]}")
                    .answer(200, "{\"join_rule\":\"invite\"}")
                    .answer(200, "{\"guest_access\":\"forbidden\"}")
                    .answer(200, "{\"membership\":\"join\"}")
                    .answer(200, "{\"chunk\":[" + member("@ada:example.org", "join", "Ada") + "]}")
                    .answer(200, "{\"chunk\":[]}");

            assertThat(
                            out(
                                    settings.formatted(homeserver.url()),
                                    centralAccount(),
                                    "members",
                                    "--project",
                                    "demo"))
                    .as("the alias's room, under the alias")
                    .isEqualTo(
                            "{\"room\":\"#porelo-demo:example.org\",\"members\":[{\"id\":\"@ada:example.org\","
                                    + "\"shown\":\"Ada\",\"state\":\"join\",\"kind\":\"person\"}]}\n");
        }
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"user_id\":\"@porelo.hosta:example.org\"}")
                    .answer(404, NOT_FOUND);

            assertThat(
                            out(
                                    settings.formatted(homeserver.url()),
                                    centralAccount(),
                                    "members",
                                    "--project",
                                    "demo"))
                    .as("an alias naming no room: nobody")
                    .isEqualTo("{\"room\":\"#porelo-demo:example.org\",\"members\":[]}\n");
        }
    }

    /** Harm guarded: who is in an open room is answered as who is in the project's. */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "members in an open central room ends 78 and leaves nothing, asking only")
    void membersRefusesAnOpenCentralRoomWithoutLeavingIt() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"user_id\":\"@porelo.hosta:example.org\"}")
                    .answer(200, "{\"joined_rooms\":[\"!room:example.org\"]}")
                    .answer(200, "{\"join_rule\":\"public\"}")
                    .answer(200, "{\"guest_access\":\"can_join\"}");

            assertThat(
                            reason(
                                    central(homeserver.url()),
                                    centralAccount(),
                                    "members",
                                    "--project",
                                    "demo"))
                    .as("not a room the project's can be")
                    .startsWith(Exit.CONFIG + " ")
                    .contains("cannot be used as the project's room");
            assertThat(homeserver.requests())
                    .as("only asked")
                    .allSatisfy(request -> assertThat(request.method()).isEqualTo("GET"));
        }
    }

    /** Harm guarded: a room under the project's alias that someone else made is answered. */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "members on the account's own homeserver in a room someone else made ends 78")
    void membersRefusesARoomTheAdministratorDidNotMake() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver
                    .answer(200, "{\"user_id\":\"@porelo:example.org\"}")
                    .answer(200, "{\"room_id\":\"!other:example.org\"}")
                    .answer(
                            200,
                            "{\"chunk\":[{\"type\":\"m.room.create\",\"sender\":\"@eve:example.org\"}]}")
                    .answer(200, "{\"join_rule\":\"invite\"}")
                    .answer(200, "{\"guest_access\":\"forbidden\"}");

            assertThat(reason("{}", ownAccount(homeserver), "members", "--project", "demo"))
                    .as("not Porelo's room")
                    .startsWith(Exit.CONFIG + " ")
                    .contains("@eve:example.org");
        }
    }

    /** Harm guarded: a homeserver's broken answer is taken for a room nobody is in. */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "members where the homeserver names no room for the alias ends 76")
    void membersRefusesAnAliasAnsweredWithNoRoom() throws Exception {
        for (final String found : List.of("{}", "{\"room_id\":null}", "{\"room_id\":\"\"}")) {
            try (FakeHomeserver homeserver = new FakeHomeserver()) {
                homeserver.answer(200, "{\"user_id\":\"@porelo:example.org\"}").answer(200, found);

                assertThat(reason("{}", ownAccount(homeserver), "members", "--project", "demo"))
                        .as("the alias answered %s", found)
                        .startsWith(Exit.PROTOCOL + " ");
            }
        }
    }

    /** Harm guarded: another login's name is taken, or none checked, before setup. */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "members on a central homeserver before setup checks the login, then answers nobody")
    void membersBeforeSetupOnACentralHomeserverChecksTheLogin() throws Exception {
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put("PORELO_MATRIX_LOGIN", "hosta");
        final String settings = central("https://matrix.example.org");

        assertThat(reason(settings, env, "members", "--project", "demo", "--login", "bob"))
                .as("a login that is not the kept one")
                .startsWith(Exit.CONFIG + " --login bob does not match");
        assertThat(reason(settings, account(), "members", "--project", "demo"))
                .as("no login at all")
                .startsWith(Exit.CONFIG + " ");
        assertThat(out(settings, env, "members", "--project", "demo"))
                .as("the configured room, nobody in it yet")
                .isEqualTo("{\"room\":\"!room:example.org\",\"members\":[]}\n");
    }

    /** Harm guarded: an empty homeserver Porelo kept ends in an error instead of nobody. */
    @Test
    @org.junit.jupiter.api.DisplayName(
            "members on the account's own homeserver with an empty homeserver kept answers nobody")
    void membersWithABlankHomeserverAnswersNobody() throws Exception {
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put(Config.HOMESERVER, " ");
        env.put(Config.ADMIN_TOKEN, "admin-token");

        assertThat(out("{}", env, "members", "--project", "demo"))
                .as("not set up")
                .isEqualTo("{\"members\":[]}\n");
    }
}
