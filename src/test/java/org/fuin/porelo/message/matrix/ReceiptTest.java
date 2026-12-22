package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.fuin.porelo.contracts.messaging.transport.ReceiptAnswer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code receipt}'s entry point: its calling shape, and how an answer is printed. What it finds is
 * held in {@code ReceiptServiceTest}, and what it answers against Tuwunel in {@code ReceiptIT}.
 */
class ReceiptTest {

    private static final String PROJECT = "!project";

    private static final String OTHER = "!admins:matrix.test";

    private static final String EVENT = "$e1";

    private FakeHomeserver homeserver;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    @BeforeEach
    void setUp() throws IOException {
        homeserver = new FakeHomeserver();
    }

    @AfterEach
    void tearDown() {
        homeserver.close();
    }

    private int receipt(final String... args) {
        final String[] all = new String[args.length + 1];
        all[0] = "receipt";
        System.arraycopy(args, 0, all, 1, args.length);
        return Main.run(
                all,
                Map.of(Config.HOMESERVER, homeserver.url(), Config.ACCESS_TOKEN, "t"),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
    }

    /** Harm guarded: Porelo reads "cannot say" as a failure and refuses the message back. */
    @Test
    @DisplayName("An answer that cannot say is 0, its state on stdout and why on stderr")
    void cannotSayIsAnAnswer() throws IOException {
        homeserver.answer(200, "{\"joined_rooms\":[]}");

        assertThat(receipt(EVENT, "--by", "@bob:matrix.test")).isEqualTo(Exit.OK);
        assertThat(MatrixClient.JSON.readTree(outBytes.toByteArray()))
                .isEqualTo(MatrixClient.JSON.readTree("{\"state\":\"unknown\"}"));
        ContractForm.holds(outBytes.toString(StandardCharsets.UTF_8), ReceiptAnswer::read);
        assertThat(errBytes.toString(StandardCharsets.UTF_8))
                .isEqualTo("receipt: cannot say: no room this account is in holds " + EVENT + "\n");
    }

    @Test
    @DisplayName("A read message is printed with the time it was read, as an instant")
    void readPrintsItsTime() throws IOException {
        homeserver
                .answer(200, "{\"joined_rooms\":[\"" + PROJECT + "\"]}")
                .answer(200, "{\"event_id\":\"" + EVENT + "\",\"room_id\":\"" + PROJECT + "\"}")
                .answer(
                        200,
                        "{\"next_batch\":\"s1\",\"rooms\":{\"join\":{\""
                                + PROJECT
                                + "\":{\"ephemeral\":{\"events\":[{\"type\":\"m.receipt\",\"content\":"
                                + "{\""
                                + EVENT
                                + "\":{\"m.read\":{\"@bob:matrix.test\":{\"ts\":1790000000000}}}}}]}}}}}");

        assertThat(receipt(EVENT, "--by", "@bob:matrix.test")).isEqualTo(Exit.OK);
        assertThat(MatrixClient.JSON.readTree(outBytes.toByteArray()))
                .isEqualTo(
                        MatrixClient.JSON.readTree(
                                "{\"state\":\"read\",\"at\":\"2026-09-21T14:13:20Z\"}"));
        ContractForm.holds(outBytes.toString(StandardCharsets.UTF_8), ReceiptAnswer::read);
    }

    @Test
    @DisplayName("Arguments not in the contract's shape are 64, and nothing is asked")
    void wrongArguments() {
        assertThat(receipt(EVENT)).isEqualTo(Exit.USAGE);
        assertThat(receipt(EVENT, "--by", "bob")).isEqualTo(Exit.USAGE);
        assertThat(receipt(EVENT, "--for", "@bob:matrix.test")).isEqualTo(Exit.USAGE);
        assertThat(homeserver.requests()).isEmpty();
    }
}
