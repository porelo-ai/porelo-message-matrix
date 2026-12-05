package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Inbound file publication through a poll. */
class InboundWriterTest extends PollFixture {

    /** Harm guarded: a message reaches Porelo with no sender, or with a signature it never had. */
    @Test
    void aMessageIsWrittenWithItsSenderAndOnlyTheSignatureItCameWith() throws Exception {
        homeserver
                .answer(200, WHOAMI)
                .answer(200, JOINED)
                .answer(
                        200,
                        sync(
                                "{\"events\":[%s,%s]}"
                                        .formatted(
                                                message("signed", "AQID"), message("bare", ""))));

        assertThat(poll()).as(stderr()).isEqualTo(Exit.OK);

        assertThat(stderr()).as("both are Porelo's, none skipped").doesNotContain("skipped");
        assertThat(inbound.resolve(name("signed"))).as("the message").hasContent("signed");
        assertThat(inbound.resolve(name("signed") + ".sender"))
                .as("the homeserver's sender")
                .hasContent("@alice:matrix.test");
        assertThat(inbound.resolve(name("signed") + ".sig"))
                .as("the signature, byte for byte")
                .hasBinaryContent(new byte[] {1, 2, 3});
        assertThat(inbound.resolve(name("bare"))).as("a message with none").hasContent("bare");
        assertThat(inbound.resolve(name("bare") + ".sig")).as("no signature file").doesNotExist();
    }

    /**
     * Harm guarded: a message delivered whose name means nothing, so its receipt cannot be sent.
     */
    @Test
    void theReferenceIsRememberedBeforeTheMessageAppears() throws Exception {
        homeserver
                .answer(200, WHOAMI)
                .answer(200, JOINED)
                .answer(200, sync("{\"events\":[%s]}".formatted(message("late", "AQID"))));
        final Path inTheWay = Files.createDirectories(inbound.resolve(name("late")));
        Files.writeString(inTheWay.resolve("held"), "so the message cannot land");

        assertThat(poll()).as("the message could not be written").isNotEqualTo(Exit.OK);

        final String reference = name("late").replace(".json", "");
        assertThat(StateDirectory.of(env()).resolve("refs").resolve(reference))
                .as("what the name stands for")
                .hasContent("$late");
    }
}
