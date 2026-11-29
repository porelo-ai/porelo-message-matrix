package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@code rename}'s entry point: its calling shape, and the name it hands on. */
class RenameTest {

    private FakeHomeserver homeserver;

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    @BeforeEach
    void setUp() throws IOException {
        homeserver = new FakeHomeserver();
    }

    @AfterEach
    void tearDown() {
        homeserver.close();
    }

    private int rename(final String... args) {
        final String[] all = new String[args.length + 1];
        all[0] = "rename";
        System.arraycopy(args, 0, all, 1, args.length);
        return Main.run(
                all,
                Map.of(Config.HOMESERVER, homeserver.url(), Config.ACCESS_TOKEN, "t"),
                new PrintStream(OutputStream.nullOutputStream()),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("A new name is 0, put on the account's own profile")
    void renamedIsZero() throws Exception {
        homeserver.answer(200, "{\"user_id\":\"@task-1:matrix.test\"}").answer(200, "{}");

        assertThat(rename("--display", "Reviewer"))
                .as(errBytes.toString(StandardCharsets.UTF_8))
                .isEqualTo(Exit.OK);
        assertThat(
                        MatrixClient.JSON
                                .readTree(homeserver.requests().getLast().body())
                                .path("displayname")
                                .asText())
                .isEqualTo("Reviewer");
    }

    @Test
    @DisplayName(
            "Arguments not in the contract's shape, or a name no client may show, are 64, and nothing is asked")
    void wrongArguments() {
        assertThat(rename()).isEqualTo(Exit.USAGE);
        assertThat(rename("--display")).isEqualTo(Exit.USAGE);
        assertThat(rename("--name", "Reviewer")).isEqualTo(Exit.USAGE);
        assertThat(rename("--display", "a@b")).isEqualTo(Exit.USAGE);
        assertThat(homeserver.requests()).isEmpty();
    }
}
