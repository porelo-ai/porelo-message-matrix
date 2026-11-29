package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@code rename}: only the name the account shows changes, under its own id. */
class RenameServiceTest {

    private FakeHomeserver homeserver;

    @BeforeEach
    void setUp() throws IOException {
        homeserver = new FakeHomeserver();
    }

    @AfterEach
    void tearDown() {
        homeserver.close();
    }

    @Test
    @DisplayName("The new name is put on the profile of the account the token is")
    void putsTheNameOnItsOwnProfile() throws Exception {
        homeserver.answer(200, "{\"user_id\":\"@task-1:matrix.test\"}").answer(200, "{}");

        new RenameService(homeserver.client("t")).rename("Reviewer");

        assertThat(homeserver.requests().getLast())
                .satisfies(
                        request -> {
                            assertThat(request.method()).isEqualTo("PUT");
                            assertThat(request.rawPath())
                                    .isEqualTo(
                                            "/_matrix/client/v3/profile/%40task-1%3Amatrix.test/displayname");
                            assertThat(
                                            MatrixClient.JSON
                                                    .readTree(request.body())
                                                    .path("displayname")
                                                    .asText())
                                    .isEqualTo("Reviewer");
                        });
    }
}
