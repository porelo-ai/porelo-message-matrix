package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Harm guarded: a homeserver's words put a token or a password on a person's terminal or into the
 * gate's log, or a refusal is told without what the homeserver said of it.
 */
class RefusalTest {

    private static final String SECRET = "Q\"7\\hidden";

    private static String of(
            final int status,
            final String body,
            final @Nullable Duration wait,
            final String... no) {
        return Refusal.of(
                new Wire.Reply(status, body.getBytes(StandardCharsets.UTF_8), new byte[0], wait),
                List.of(no));
    }

    private static String error(final String errcode, final String error) {
        return MatrixClient.JSON
                .createObjectNode()
                .put("errcode", errcode)
                .put("error", error)
                .toString();
    }

    @Test
    void anEchoedSecretIsLeftOutAndTheRestStays() {
        assertThat(
                        of(
                                401,
                                error("M_UNKNOWN_TOKEN", "bad " + SECRET + "\u001b[2J here"),
                                null,
                                SECRET))
                .isEqualTo("401 M_UNKNOWN_TOKEN: bad *** [2J here");
    }

    @Test
    void aSecretInAQuotedRequestIsLeftOutToo() {
        final String request =
                MatrixClient.JSON.createObjectNode().put("password", SECRET).toString();
        assertThat(of(400, error("M_BAD_JSON", request), null, SECRET))
                .as("quoted in an error")
                .doesNotContain("hidden");
        assertThat(of(502, "cannot pass on " + request, null, SECRET))
                .as("quoted in a proxy's page")
                .doesNotContain("hidden");
    }

    @Test
    void aSecretIsFoundAtAnyDepthOfTheRequest() throws Exception {
        assertThat(
                        Refusal.secretsIn(
                                MatrixClient.JSON.readTree(
                                        "{\"password\":\"p\",\"auth\":{\"token\":\"t\"}}")))
                .containsExactly("p", "t");
    }

    @Test
    void aPageShowsItsFirstLineCut() {
        final String shown = of(502, "\n<h1>" + "x".repeat(3000) + "</h1>\nsecond", null);
        assertThat(shown).startsWith("502 <h1>xxx").endsWith("...").doesNotContain("second");
        assertThat(shown.length()).as("its length").isLessThan(1020);
    }

    @Test
    void theLongerWaitCountsInWholeSeconds() {
        final String body = "{\"errcode\":\"M_LIMIT_EXCEEDED\",\"retry_after_ms\":2500}";
        assertThat(of(429, body, Duration.ofSeconds(2)))
                .isEqualTo("429 M_LIMIT_EXCEEDED, to wait 3 s");
        assertThat(of(429, body, Duration.ofSeconds(9))).endsWith("to wait 9 s");
        assertThat(of(503, "{}", Duration.ofSeconds(4))).endsWith("to wait 4 s");
    }

    @Test
    void anAcceptedAnswerShowsNothingOfItsBody() {
        assertThat(of(200, "{\"access_token\":\"new\",\"error\":\"new\"}", null)).isEqualTo("200");
    }

    /** Harm guarded: a password with a space, echoed as an address writes it, stands in a log. */
    @Test
    void aSecretInAnAddressIsLeftOutHoweverItsSpaceIsWritten() {
        assertThat(Refusal.clean("no blue%20sky, blue+sky or blue sky", List.of("blue sky")))
                .isEqualTo("no ***, *** or ***");
    }
}
