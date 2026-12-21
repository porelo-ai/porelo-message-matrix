package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Guards the lifecycle verbs' command shapes before any credentials or network are needed. */
class LifecycleTest {

    /** Harm guarded: a display option conceals a mistaken lifecycle command. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "setup --project demo --conversation c",
                "retire --project demo --conversation c --task t",
                "join --project demo --conversation c --person alice",
                "part --project demo --conversation c --person alice",
                "clear --project demo"
            })
    void displayIsRefusedOnOtherLifecycleVerbs(final String command) {
        final String[] args = (command + " --display Alice").split(" ");
        org.assertj.core.api.Assertions.assertThat(reason("{}", Map.of(), args))
                .as("display is refused by the command shape before configuration")
                .startsWith(Exit.USAGE + " usage: " + args[0]);
    }

    @org.junit.jupiter.api.io.TempDir private java.nio.file.Path dir;

    /**
     * Harm guarded: a verb with no conversation makes or reads a project's room, or reaches a
     * homeserver, before it is refused.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "setup --project demo",
                "enroll --project demo --task porelo-demo-t",
                "retire --project demo --task porelo-demo-t",
                "join --project demo --person p",
                "part --project demo --person p",
                "members --project demo",
                "close --project demo"
            })
    void everyVerbButClearNeedsAConversation(final String command) throws Exception {
        final String[] args = command.split(" ");
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final String settings =
                    "{\"homeserver\":\""
                            + homeserver.url().replace("127.0.0.1", "gate.localhost")
                            + "\"}";
            assertThat(reason(settings, centralAccount(), args))
                    .as("%s is refused by its shape", command)
                    .startsWith(Exit.USAGE + " usage: " + args[0]);
            assertThat(homeserver.requests())
                    .as("no request reaches a homeserver before %s is refused", command)
                    .isEmpty();
        }
    }

    /** Harm guarded: a person is given a password or a token of an account of their own here. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"--reset", "--token"})
    void joinTakesNoPasswordOrTokenOption(final String option) {
        assertThat(
                        reason(
                                GATE,
                                centralAccount(),
                                "join",
                                "--project",
                                "demo",
                                "--conversation",
                                "c",
                                "--person",
                                "alice",
                                option))
                .startsWith(Exit.USAGE + " usage: join");
    }

    /** The reason a person reads, so a refusal is told from another that answers the same code. */
    private String reason(
            final String settings, final Map<String, String> env, final String... args) {
        try {
            Lifecycle.run(
                    args[0],
                    List.of(args).subList(1, args.length),
                    env,
                    new java.io.ByteArrayInputStream(
                            settings.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
            return "";
        } catch (final Failure failure) {
            return failure.exitCode() + " " + failure.getMessage();
        }
    }

    private Map<String, String> account() {
        return Map.of("HOME", dir.toString(), "XDG_CONFIG_HOME", dir.resolve("config").toString());
    }

    /**
     * Harm guarded: the old setting still chooses a token from a file, or an account is registered
     * before the setting is refused.
     */
    @Test
    void settingsNamingARegistrationTokenFileAreRefusedBeforeAnything() throws Exception {
        final java.nio.file.Path file =
                java.nio.file.Files.writeString(dir.resolve("token"), "from-the-file");
        java.nio.file.Files.setPosixFilePermissions(
                file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        final String named = "{\"registration_token_file\":\"" + file + "\"}";

        org.assertj.core.api.Assertions.assertThat(
                        reason(
                                named,
                                account(),
                                "setup",
                                "--project",
                                "demo",
                                "--conversation",
                                "c",
                                "--login",
                                "hosta"))
                .as("refused by name, with no homeserver reached")
                .startsWith(Exit.CONFIG + " the project's settings name 'registration_token_file'");
    }

    /** Harm guarded: an invalid suffix can claim another login's accounts. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "a.b",
                "Bob",
                "porelo",
                "porelo-x",
                "a12345678901234567890123456789012",
                "1bob",
                "bob=",
                ""
            })
    void invalidLoginsAreRefusedBeforeAnyRequest(final String login) {
        org.assertj.core.api.Assertions.assertThat(
                        reason(
                                GATE,
                                account(),
                                "setup",
                                "--project",
                                "demo",
                                "--conversation",
                                "c",
                                "--login",
                                login))
                .as("the suffix '%s' must never reach the homeserver", login)
                .startsWith(Exit.CONFIG + " ")
                .contains("login", "lower-case", "32", "porelo");
        final Map<String, String> env = new java.util.HashMap<>(centralAccount());
        env.put("PORELO_MATRIX_LOGIN", login);
        org.assertj.core.api.Assertions.assertThat(
                        reason(
                                GATE,
                                env,
                                "retire",
                                "--project",
                                "demo",
                                "--conversation",
                                "c",
                                "--task",
                                "work"))
                .as("kept login names follow the same rule")
                .startsWith(Exit.CONFIG + " ")
                // An empty kept login is the account's own homeserver's mark: no login at all.
                .contains("login", login.isEmpty() ? "--login" : "lower-case");
    }

    /** Harm guarded: one login's saved credentials are used to provision another's accounts. */
    @Test
    void aLoginMustMatchTheKeptLogin() {
        org.assertj.core.api.Assertions.assertThat(
                        reason(
                                GATE,
                                centralAccount(),
                                "setup",
                                "--project",
                                "demo",
                                "--conversation",
                                "c",
                                "--login",
                                "bob"))
                .as("a mismatched login is refused before registration")
                .startsWith(Exit.CONFIG + " --login bob does not match PORELO_MATRIX_LOGIN");
    }

    /**
     * Harm guarded: a caller using the obsolete option provisions accounts with the wrong scope.
     */
    @Test
    void centralVerbsRefuseTheMachineOption() {
        for (final String verb : List.of("setup", "enroll", "retire", "join", "part", "clear")) {
            org.assertj.core.api.Assertions.assertThat(
                            reason("{}", account(), verb, "--project", "demo", "--machine", "bob"))
                    .as("%s no longer takes --machine", verb)
                    .startsWith(Exit.USAGE + " usage:");
        }
    }

    private Map<String, String> centralAccount() {
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put(Config.MACHINE_SECRET, "machine-secret");
        env.put(Config.ADMIN_TOKEN, "admin-token");
        env.put("PORELO_MATRIX_LOGIN", "hosta");
        return env;
    }

    /** This machine's gate under a name that nothing answers, so no verb gets past its checks. */
    private static final String GATE = "{\"homeserver\":\"http://gate.localhost:1\"}";

    /**
     * Harm guarded: a task enrolled under a name the room's readers do not take as a task of its
     * project gets no line meant for it, and nothing says so.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "porelo-demo_x",
                "porelo-other-x",
                "porelo-demo-",
                "worker",
                "porelo-demo-x.",
                "porelo-relay-demo-x"
            })
    void enrollRefusesATaskNameMembersCannotReadBack(final String task) {
        org.assertj.core.api.Assertions.assertThat(
                        reason(
                                GATE,
                                centralAccount(),
                                "enroll",
                                "--project",
                                "demo",
                                "--conversation",
                                "c",
                                "--task",
                                task))
                .as("'%s' is refused before any request", task)
                .startsWith(Exit.CONFIG + " ")
                .contains("porelo-demo-<task>");
    }

    /** The name members reads as a task of its project. */
    @Test
    void aTaskNameOfTheProjectIsATask() {
        assertThat(Members.task("porelo-demo-x", "demo")).as("the contract's form").isTrue();
        assertThat(Members.task("porelo-demo-a.b", "demo")).as("a dot inside the task").isTrue();
        assertThat(Members.task("porelo-demo_x", "demo")).as("porelo's container form").isFalse();
        assertThat(Members.task("porelo-demo-x.", "demo"))
                .as("a trailing dot, which the host's gate refuses before the login")
                .isFalse();
        assertThat(Members.task("porelo-relay-x", "relay"))
                .as("a relay's name stays a helper's, even in a project called relay")
                .isFalse();
    }

    /** Harm guarded: an option members has no use for is taken silently. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"--task t", "--person p", "--display D", "--reset", "--token"})
    void membersRefusesOptionsItHasNoUseFor(final String option) {
        final List<String> args =
                new java.util.ArrayList<>(
                        List.of("members", "--project", "demo", "--conversation", "c"));
        args.addAll(List.of(option.split(" ")));

        assertThat(reason("{}", account(), args.toArray(String[]::new)))
                .as(option)
                .startsWith(Exit.USAGE + " usage: members");
    }
}
