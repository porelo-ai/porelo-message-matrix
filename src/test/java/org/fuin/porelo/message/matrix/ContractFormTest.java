package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.contracts.messaging.transport.JoinAnswer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Harm guarded: a check of the documents that passes whatever they hold. */
class ContractFormTest {

    @Test
    void aDocumentOfTheContractHolds() {
        ContractForm.holds(
                "{\"where\":{\"homeserver\":\"unix:/s\",\"loopback\":false},\"user\":\"@a:s\","
                        + "\"room\":\"#r:s\",\"shown\":\"x\"}",
                JoinAnswer::read);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"where\":{\"homeserver\":\"unix:/s\"},\"user\":\"@a:s\",\"room\":\"#r:s\",\"invited\":true}",
                "{\"where\":{\"homeserver\":\"unix:/s\",\"password\":\"x\"},\"user\":\"@a:s\",\"room\":\"#r:s\"}",
                "{\"where\":{\"homeserver\":\"unix:/s\",\"loopback\":\"false\"},\"user\":\"@a:s\",\"room\":\"#r:s\"}",
                "{\"login\":{\"homeserver\":\"unix:/s\"},\"user\":\"@a:s\",\"room\":\"#r:s\"}"
            })
    void aMemberTheContractDoesNotKnowOrOfAnotherTypeFails(final String written) {
        assertThatThrownBy(() -> ContractForm.holds(written, JoinAnswer::read))
                .isInstanceOf(AssertionError.class);
    }
}
