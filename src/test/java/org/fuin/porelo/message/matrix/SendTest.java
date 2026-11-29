package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code send}'s entry point: its calling shape, its configuration and what it prints. What it
 * sends is held in {@code SendServiceTest}, and that Tuwunel takes it in {@code SendIT}.
 */
class SendTest {

    private static final String TOKEN = "syt_test_token_that_must_never_be_printed";

    private static final String ROOM = "!project:matrix.test";

    private static final String ROOM_IN_PATH = "%21project%3Amatrix.test";

    /**
     * The bytes that most often do not survive a text transport: non-ASCII, a tab, a CRLF, a final
     * newline.
     */
    private static final String MESSAGE = "Grüße aus dem Raum ✓\n\tline two\r\nline three\n";

    private static final byte[] SIGNATURE = {0, 1, 2, (byte) 0xfe, (byte) 0xff, '\n', '-', '-'};

    @TempDir private Path dir;

    private FakeHomeserver homeserver;

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();

    private Path message;

    private Path signature;

    @BeforeEach
    void setUp() throws IOException {
        homeserver = new FakeHomeserver();
        message = Files.writeString(dir.resolve("message"), MESSAGE, StandardCharsets.UTF_8);
        signature = Files.write(dir.resolve("message.sig"), SIGNATURE);
    }

    @AfterEach
    void tearDown() {
        homeserver.close();
    }

    private int send(final String... args) {
        return send(Map.of(Config.HOMESERVER, homeserver.url(), Config.ACCESS_TOKEN, TOKEN), args);
    }

    private int send(final Map<String, String> env, final String... args) {
        final String[] all = new String[args.length + 1];
        all[0] = "send";
        System.arraycopy(args, 0, all, 1, args.length);
        return Main.run(
                all,
                env,
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
    }

    private int sendMessage() {
        return send(message.toString(), signature.toString(), "--to", ROOM);
    }

    private String stderr() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("it prints the event as its reference, the one line on stdout, for Porelo to keep")
    void printsReference() throws IOException {
        homeserver.answer(200, "{\"event_id\":\"$abc\"}");

        sendMessage();

        assertThat(outBytes.toString(StandardCharsets.UTF_8))
                .isEqualTo("{\"reference\":\"$abc\"}" + System.lineSeparator());
    }

    @Test
    @DisplayName("a room id longer than the specification allows is 64")
    void roomIdTooLong() {
        assertThat(send(message.toString(), signature.toString(), "--to", "!" + "a".repeat(255)))
                .isEqualTo(Exit.USAGE);
        assertThat(homeserver.requests()).isEmpty();
    }

    @ParameterizedTest(name = "--to {0}")
    @CsvSource({"#alias:matrix.test", "room:matrix.test", "!", "'!room with space'", "''"})
    @DisplayName("an address that is not a room id is 64, and nothing reaches the homeserver")
    void notARoomId(final String to) {
        assertThat(send(message.toString(), signature.toString(), "--to", to))
                .isEqualTo(Exit.USAGE);
        assertThat(homeserver.requests()).isEmpty();
    }

    @Test
    @DisplayName("arguments not in the contract's shape are 64")
    void wrongArguments() {
        assertThat(send(message.toString(), "--to", ROOM)).isEqualTo(Exit.USAGE);
        assertThat(send(message.toString(), signature.toString(), "--at", ROOM))
                .isEqualTo(Exit.USAGE);
        assertThat(send(message.toString(), signature.toString(), "--shown", message.toString()))
                .isEqualTo(Exit.USAGE);
        assertThat(send(message.toString(), signature.toString(), "--to", ROOM, "--to", ROOM))
                .isEqualTo(Exit.USAGE);
        assertThat(send(message.toString(), signature.toString(), "--to", ROOM, "--shown"))
                .isEqualTo(Exit.USAGE);
        assertThat(homeserver.requests()).isEmpty();
    }

    @Test
    @DisplayName("without the homeserver or the token in the environment it is 78")
    void missingConfiguration() {
        assertThat(
                        send(
                                Map.of(Config.HOMESERVER, homeserver.url()),
                                message.toString(),
                                signature.toString(),
                                "--to",
                                ROOM))
                .isEqualTo(Exit.CONFIG);
        assertThat(
                        send(
                                Map.of(Config.ACCESS_TOKEN, TOKEN),
                                message.toString(),
                                signature.toString(),
                                "--to",
                                ROOM))
                .isEqualTo(Exit.CONFIG);
        assertThat(stderr()).contains(Config.HOMESERVER, Config.ACCESS_TOKEN).doesNotContain(TOKEN);
    }

    /** Harm guarded: a room id the homeserver can hold is refused, or one it cannot is sent. */
    @ParameterizedTest(name = "{0} bytes")
    @CsvSource({"255, 0", "256, 64"})
    void aRoomIdIsTakenUpToItsLimit(final int bytes, final int exit) {
        homeserver.answer(200, "{\"event_id\":\"$abc\"}");
        final String id = "!" + "a".repeat(bytes - 1);

        assertThat(send(message.toString(), signature.toString(), "--to", id))
                .as("%d bytes: %s", bytes, stderr())
                .isEqualTo(exit);
    }

    /** Harm guarded: a question for the operator goes to another person's task or relay. */
    @ParameterizedTest(name = "--to {0}")
    @CsvSource({
        "@t.bob:matrix.test",
        "@porelo.bob:matrix.test",
        "@porelo:matrix.test",
        "@bob:other.test"
    })
    @DisplayName("on a central homeserver a direct chat goes only to a person's own account")
    void centralDirectChatOnlyToAPerson(final String to) {
        homeserver.answer(200, "{\"user_id\":\"@t.alice:matrix.test\"}");

        final int exit =
                send(
                        Map.of(
                                Config.HOMESERVER,
                                homeserver.url(),
                                Config.ACCESS_TOKEN,
                                TOKEN,
                                Config.LOGIN,
                                "alice"),
                        message.toString(),
                        signature.toString(),
                        "--to",
                        to);

        assertThat(exit).as("refused").isEqualTo(Exit.CONFIG);
        assertThat(stderr()).as("why").contains(to);
        assertThat(homeserver.requests())
                .as("only whoami was asked, no chat opened and nothing sent")
                .singleElement()
                .satisfies(r -> assertThat(r.rawPath()).contains("whoami"));
    }
}
