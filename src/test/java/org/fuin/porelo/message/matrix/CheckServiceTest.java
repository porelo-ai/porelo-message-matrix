package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CheckServiceTest {

    private static final String TOKEN = "syt_test_token_that_must_never_be_printed";

    private FakeHomeserver homeserver;

    @BeforeEach
    void setUp() throws IOException {
        homeserver = new FakeHomeserver();
    }

    @AfterEach
    void tearDown() {
        homeserver.close();
    }

    private static CheckService service(final String url) throws Failure {
        return new CheckService(new MatrixClient(new Config(URI.create(url), TOKEN, null, true)));
    }

    private void check() throws Failure {
        service(homeserver.url()).check();
    }

    @Test
    @DisplayName("A homeserver that knows the token is usable, having only asked whose token it is")
    void usable() throws Failure {
        homeserver.answer(200, "{\"user_id\":\"@bob:matrix.test\"}");

        check();

        assertThat(homeserver.requests())
                .singleElement()
                .satisfies(
                        request -> {
                            assertThat(request.method()).isEqualTo("GET");
                            assertThat(request.rawPath())
                                    .isEqualTo("/_matrix/client/v3/account/whoami");
                        });
    }

    @ParameterizedTest(name = "status {0}")
    @CsvSource({
        "401, M_UNKNOWN_TOKEN",
        "403, M_FORBIDDEN",
        "500, M_UNKNOWN",
        "429, M_LIMIT_EXCEEDED"
    })
    @DisplayName(
            "Whatever the homeserver refuses is not usable, with the reason and never the token")
    void refused(final int status, final String errcode) {
        homeserver.answer(status, "{\"errcode\":\"" + errcode + "\",\"error\":\"no\"}");

        assertThatThrownBy(this::check)
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure ->
                                assertThat(failure.exitCode()).isEqualTo(CheckService.NOT_USABLE))
                .hasMessageContaining(errcode)
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    @DisplayName("An unreachable homeserver is not usable")
    void unreachable() throws IOException {
        final int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        assertThatThrownBy(() -> service("http://127.0.0.1:" + closedPort).check())
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure ->
                                assertThat(failure.exitCode()).isEqualTo(CheckService.NOT_USABLE))
                .hasMessageContaining("not reachable");
    }

    @Test
    @DisplayName("An answer that names nobody is not usable")
    void answerWithoutUser() {
        homeserver.answer(200, "{}");

        assertThatThrownBy(this::check)
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure ->
                                assertThat(failure.exitCode()).isEqualTo(CheckService.NOT_USABLE));
    }
}
