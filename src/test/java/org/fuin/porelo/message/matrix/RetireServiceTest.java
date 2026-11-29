package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The {@code retire} verb's use case, called on its service with no stdin or stdout. */
class RetireServiceTest {

    @org.junit.jupiter.api.io.TempDir private java.nio.file.Path dir;

    /**
     * Harm guarded: retire on the account's own homeserver deactivates a person's account, or the
     * administrator's, named as the task.
     */
    @ParameterizedTest
    @ValueSource(strings = {"alice", "porelo", "porelo-relay-demo", "porelo-other-t"})
    @DisplayName("retire on the own homeserver refuses a name that is no task of the project")
    void retireRefusesANameThatIsNoTask(final String name) throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            final Map<String, String> env = new HashMap<>();
            env.put("HOME", dir.toString());
            env.put("XDG_CONFIG_HOME", dir.resolve("config").toString());
            env.put(Config.HOMESERVER, homeserver.url());
            env.put(Config.ADMIN_TOKEN, "admin-token");
            try {
                LifecycleServices.out(
                        "{}",
                        env,
                        new PodmanUnit(Map.of()),
                        "retire",
                        "--project",
                        "demo",
                        "--task",
                        name);
                org.assertj.core.api.Assertions.fail("retired " + name);
            } catch (final Failure failure) {
                assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG);
                assertThat(failure.getMessage()).contains("is not a task name of project demo");
            }
            assertThat(homeserver.requests()).as("nothing is asked of the homeserver").isEmpty();
        }
    }
}
