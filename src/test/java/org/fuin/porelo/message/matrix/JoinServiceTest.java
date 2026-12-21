package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The {@code join} verb's use case, called on its service with no stdin or stdout. */
class JoinServiceTest {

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
    @DisplayName("join without a conversation is a usage error, before anything is read")
    void joinNeedsAConversation() {
        assertThat(reason(GATE, "join", "--project", "demo", "--person", "alice"))
                .startsWith(Exit.USAGE + " usage: join --project <project> --conversation <name>");
    }
}
