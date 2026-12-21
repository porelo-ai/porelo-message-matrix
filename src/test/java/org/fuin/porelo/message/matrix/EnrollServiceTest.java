package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The {@code enroll} verb's use case, called on its service with no stdin or stdout. */
class EnrollServiceTest {

    /** The machine's gate, which these tests never reach: each refusal comes before any request. */
    private static final String GATE = "{\"homeserver\":\"unix:/run/gate-sample/client.sock\"}";

    @TempDir private Path dir;

    private Map<String, String> account() {
        return Map.of("HOME", dir.toString(), "XDG_CONFIG_HOME", dir.resolve("config").toString());
    }

    /** The reason a person reads, so a refusal is told from another that answers the same code. */
    private String reason(final String settings, final String... args) {
        try {
            LifecycleServices.out(settings, account(), args);
            return "";
        } catch (final Failure failure) {
            return failure.exitCode() + " " + failure.getMessage();
        }
    }

    /** Harm guarded: the verb acts in a project's room, which only a conversation has now. */
    @Test
    @DisplayName("enroll without a conversation is a usage error, before anything is read")
    void enrollNeedsAConversation() {
        assertThat(reason(GATE, "enroll", "--project", "demo", "--task", "porelo-demo-t"))
                .startsWith(
                        Exit.USAGE + " usage: enroll --project <project> --conversation <name>");
    }

    /** Harm guarded: a person's or the machinery's account is enrolled as a task of the project. */
    @ParameterizedTest
    @ValueSource(strings = {"alice", "porelo", "porelo-relay-demo", "porelo-demo-t."})
    @DisplayName("enroll refuses a name that is no task of the project, asking nothing")
    void enrollRefusesANameThatIsNoTask(final String name) {
        assertThat(
                        reason(
                                GATE,
                                "enroll",
                                "--project",
                                "demo",
                                "--conversation",
                                "c",
                                "--task",
                                name,
                                "--login",
                                "alice"))
                .startsWith(Exit.CONFIG + " '" + name + "' is not a task name of project demo");
    }
}
