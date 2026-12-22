package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.Function;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.base.WireRecord;

/**
 * Holds a document this transport wrote to contract Transport: read into its record and written
 * again, nothing of it may be lost. Harm guarded: Porelo refuses a document with a member of
 * another type, and passes over a member the contract does not know, so its content is lost.
 */
final class ContractForm {

    private ContractForm() {}

    static void holds(
            final String written,
            final Function<Object, ? extends Reading<? extends WireRecord>> read) {
        final Object document = Json.parse(written);
        final Reading<? extends WireRecord> reading = read.apply(document);
        assertThat(reading.faults()).as("faults of %s", written).isEmpty();
        assertThat(Json.parse(reading.orThrow().toJson()))
                .as("read into the contract's record and written again")
                .isEqualTo(document);
    }
}
