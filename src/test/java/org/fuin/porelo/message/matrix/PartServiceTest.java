package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The {@code part} verb's use case, called on its service with no stdin or stdout. */
class PartServiceTest {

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
    @DisplayName("part without a conversation is a usage error, before anything is read")
    void partNeedsAConversation() {
        assertThat(reason(GATE, "part", "--project", "demo", "--person", "alice"))
                .startsWith(Exit.USAGE + " usage: part --project <project> --conversation <name>");
    }

    /** Harm guarded: part kicks or locks a machinery account under a person's name. */
    @Test
    @DisplayName("part refuses a person's name beginning with porelo- with 78, before any request")
    void partRefusesAMachineryName() {
        final Map<String, String> env = new java.util.HashMap<>(account());
        env.put(Config.LOGIN, "hosta");
        env.put(Config.ADMIN_TOKEN, "admin-token");
        String reason;
        try {
            LifecycleServices.out(
                    GATE,
                    env,
                    "part",
                    "--project",
                    "demo",
                    "--conversation",
                    "c",
                    "--person",
                    "porelo-admin");
            reason = "";
        } catch (final Failure failure) {
            reason = failure.exitCode() + " " + failure.getMessage();
        }

        assertThat(reason)
                .as("refused by the login rule, the gate never asked")
                .startsWith(Exit.CONFIG + " ")
                .contains("nor a name starting with 'porelo-'");
    }
}
