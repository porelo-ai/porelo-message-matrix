package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Harm guarded: one conversation's room or relay taken for another's, or another login's. */
class ConversationTest {

    @ParameterizedTest
    @CsvSource({
        "#porelo-demo+plan-7:example.org, true",
        "#porelo-demo-x+plan-7:example.org, false",
        "#porelo-demo:example.org, false",
        "#porelo-demo+:example.org, false",
        "#porelo-demo+plan-7:other.org, false",
        "#porelo-demo+plan+7:example.org, false",
        "#porelo-demo+Plan:example.org, false"
    })
    void onlyAConversationOfTheProjectIsOne(final String alias, final boolean expected) {
        assertThat(Conversation.read("demo", "example.org", alias) != null)
                .as("%s as a conversation of demo", alias)
                .isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
        "porelo-relay-demo+plan-7.alice, true",
        "porelo-relay-demo+plan-7.bob, false",
        "porelo-relay-demo+plan-7, false",
        "porelo-relay-demo+plan.7.alice, false",
        "porelo-relay-+plan-7.alice, false",
        "porelo-demo+plan-7.alice, false",
        "porelo+x.alice, false",
        "x+y.alice, false"
    })
    void theGateTakesAPlusOnlyInTheCallersOwnRelay(final String name, final boolean expected) {
        assertThat(GateRules.belongs(name, "alice"))
                .as("%s as an account of alice", name)
                .isEqualTo(expected);
    }

    /** Harm guarded: the longest names Porelo takes make a relay the gate refuses. */
    @Test
    void theLongestNamesStillPassTheGate() {
        final String login = "a".repeat(32);
        final String relay = new Conversation("p".repeat(121), "c".repeat(48)).relay(login);

        assertThat(GateRules.belongs(relay, login)).as("a relay of %d", relay.length()).isTrue();
        assertThat(GateRules.belongs("x" + relay, login)).as("one longer").isFalse();
    }
}
