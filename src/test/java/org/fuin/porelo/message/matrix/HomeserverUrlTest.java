package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.TextNode;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Harm guarded: a credential written into the homeserver's URL, as user-info, query or fragment,
 * shown in a refusal that Porelo logs, or sent along with every request.
 */
class HomeserverUrlTest {

    private static final String MARKER = "marker-5b1e";

    /** Every way a credential can be written into the URL, or into text that is no URL. */
    static List<String> credentials() {
        return List.of(
                "https://user:" + MARKER + "@matrix.example.org",
                "https://user%40x:" + MARKER + "@matrix.example.org",
                "https://matrix.example.org/?access_token=" + MARKER,
                "https://matrix.example.org/#" + MARKER,
                "https://matrix example.org/?t=" + MARKER,
                "http://user:" + MARKER + "@matrix.example.org",
                "http://user:" + MARKER + "@gate.localhost:8008",
                "http://gate.localhost:8008/?t=" + MARKER,
                "http://gate.localhost:8008/#" + MARKER,
                "unix:/run/x.sock?t=" + MARKER,
                "ftp://user:" + MARKER + "@matrix.example.org",
                "https:" + MARKER,
                "https:///" + MARKER,
                "https://user:" + MARKER + "@host_name",
                MARKER,
                "syt_" + MARKER);
    }

    @ParameterizedTest
    @MethodSource("credentials")
    @DisplayName("PORELO_MATRIX_HOMESERVER with a credential in it is refused without showing it")
    void theEnvironmentsUrlIsRefusedUnshown(final String url) {
        assertThatThrownBy(() -> Config.homeserver(url))
                .as("refused")
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode())
                                    .as("invalid configuration")
                                    .isEqualTo(Exit.CONFIG);
                            assertThat(failure.getMessage())
                                    .as("the refusal")
                                    .doesNotContain(MARKER);
                            assertThat(failure.getCause())
                                    .as("what a failed test report would show of its cause")
                                    .satisfiesAnyOf(
                                            cause -> assertThat(cause).isNull(),
                                            cause ->
                                                    assertThat(cause.toString())
                                                            .doesNotContain(MARKER));
                        });
    }

    @ParameterizedTest
    @MethodSource("credentials")
    @DisplayName("A project's homeserver with a credential in it is refused without showing it")
    void theProjectsUrlIsRefusedUnshown(final String url) {
        assertThatThrownBy(() -> Settings.homeserver(TextNode.valueOf(url)))
                .as("refused")
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode())
                                    .as("invalid configuration")
                                    .isEqualTo(Exit.CONFIG);
                            assertThat(failure.getMessage())
                                    .as("the refusal")
                                    .doesNotContain(MARKER);
                            assertThat(failure.getCause())
                                    .as("what a failed test report would show of its cause")
                                    .satisfiesAnyOf(
                                            cause -> assertThat(cause).isNull(),
                                            cause ->
                                                    assertThat(cause.toString())
                                                            .doesNotContain(MARKER));
                        });
    }
}
