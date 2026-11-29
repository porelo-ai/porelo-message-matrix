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

class CheckTest {

    private static final String TOKEN = "syt_test_token_that_must_never_be_printed";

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

    private int check(final Map<String, String> env, final String... args) {
        final String[] all = new String[args.length + 1];
        all[0] = "check";
        System.arraycopy(args, 0, all, 1, args.length);
        return Main.run(
                all,
                env,
                new PrintStream(OutputStream.nullOutputStream()),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
    }

    private int check() {
        return check(Map.of(Config.HOMESERVER, homeserver.url(), Config.ACCESS_TOKEN, TOKEN));
    }

    private int checkWithInput(final Map<String, String> env, final String input) {
        return Main.run(
                new String[] {"check"},
                env,
                new java.io.ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(OutputStream.nullOutputStream()),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
    }

    /** Harm guarded: a token only found where another process of the account reads it. */
    @Test
    @DisplayName("With the token on its input alone, the homeserver is asked with it")
    void takesItsTokenOnItsInput() {
        homeserver.answer(200, "{\"user_id\":\"@bob:matrix.test\"}");

        assertThat(
                        checkWithInput(
                                Map.of(),
                                "{\"secrets\":{\""
                                        + Config.HOMESERVER
                                        + "\":\""
                                        + homeserver.url()
                                        + "\",\""
                                        + Config.ACCESS_TOKEN
                                        + "\":\""
                                        + TOKEN
                                        + "\"}}"))
                .as(stderr())
                .isEqualTo(Exit.OK);
        assertThat(homeserver.requests())
                .singleElement()
                .satisfies(
                        request ->
                                assertThat(request.authorization()).isEqualTo("Bearer " + TOKEN));
    }

    /** Harm guarded: a stale token in the environment is sent beside the input's secrets. */
    @Test
    @DisplayName(
            "With secrets on its input, a token in its environment is not used: 2, nothing asked")
    void readsNoTokenFromTheEnvironmentBesideTheInput() {
        assertThat(
                        checkWithInput(
                                Map.of(Config.ACCESS_TOKEN, TOKEN),
                                "{\"secrets\":{\""
                                        + Config.HOMESERVER
                                        + "\":\""
                                        + homeserver.url()
                                        + "\"}}"))
                .isEqualTo(CheckService.NOT_USABLE);
        assertThat(stderr()).contains(Config.ACCESS_TOKEN + " is not set");
        assertThat(homeserver.requests()).isEmpty();
    }

    /** Harm guarded: Porelo reads an answer the contract does not know for check. */
    @Test
    @DisplayName("Input it cannot take is 2, as every reason check is not usable")
    void refusedInputIsNotUsable() {
        assertThat(checkWithInput(Map.of(), "{\"secrets\":{\"PATH\":\"/tmp\"}}"))
                .isEqualTo(CheckService.NOT_USABLE);
        assertThat(homeserver.requests()).isEmpty();
    }

    /** Harm guarded: development's switch, given the new way, is used without its warning. */
    @Test
    @DisplayName("TLS_VERIFY=off on the input warns as it does from the environment")
    void warnsOfVerifyOffOnTheInput() {
        checkWithInput(Map.of(), "{\"secrets\":{\"" + Config.TLS_VERIFY + "\":\"off\"}}");

        assertThat(stderr()).contains(Config.VERIFY_OFF_WARNING);
    }

    private String stderr() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("Missing configuration is 2, naming what is missing")
    void missingConfiguration() {
        assertThat(check(Map.of(Config.HOMESERVER, homeserver.url())))
                .isEqualTo(CheckService.NOT_USABLE);
        assertThat(stderr()).contains(Config.ACCESS_TOKEN);
        assertThat(homeserver.requests()).isEmpty();
    }

    @Test
    @DisplayName("A homeserver that knows the token is usable: 0, and nothing is printed")
    void usableIsZero() {
        homeserver.answer(200, "{\"user_id\":\"@bob:matrix.test\"}");

        assertThat(check()).as(stderr()).isEqualTo(Exit.OK);
        assertThat(stderr()).isEmpty();
    }

    @Test
    @DisplayName(
            "A homeserver that refuses the token is 2, its reason on stderr and never the token")
    void refusedIsTwo() {
        homeserver.answer(401, "{\"errcode\":\"M_UNKNOWN_TOKEN\",\"error\":\"no\"}");

        assertThat(check()).isEqualTo(CheckService.NOT_USABLE);
        assertThat(stderr())
                .startsWith(Main.NAME + " check: ")
                .contains("M_UNKNOWN_TOKEN")
                .doesNotContain(TOKEN);
    }
}
