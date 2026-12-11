package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Harm guarded: a caller's first value of a flag given twice dropped without a word. */
class LifecycleOptionsTest {

    static Stream<Arguments> repeated() {
        return Stream.of(
                Arguments.of("setup", List.of("--project", "a", "--project", "b")),
                Arguments.of("members", List.of("--project", "a", "--project", "a")),
                Arguments.of("enroll", List.of("--project", "a", "--task", "t", "--task", "u")),
                Arguments.of("retire", List.of("--project", "a", "--task", "t", "--project", "b")),
                Arguments.of("join", List.of("--project", "a", "--person", "p", "--person", "q")),
                Arguments.of("part", List.of("--person", "p", "--project", "a", "--person", "p")),
                Arguments.of("clear", List.of("--project", "a", "--project", "b")),
                Arguments.of(
                        "join", List.of("--project", "a", "--person", "p", "--reset", "--reset")),
                Arguments.of(
                        "join", List.of("--project", "a", "--person", "p", "--token", "--token")),
                Arguments.of(
                        "setup", List.of("--project", "a", "--loopback-only", "--loopback-only")),
                Arguments.of("clear", List.of("--project", "a", "--login", "x", "--login", "y")),
                Arguments.of(
                        "enroll",
                        List.of(
                                "--project",
                                "a",
                                "--task",
                                "t",
                                "--display",
                                "A",
                                "--display",
                                "B")));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("repeated")
    void aFlagGivenTwiceIsRefusedAsUsage(final String verb, final List<String> args) {
        assertThatThrownBy(() -> LifecycleOptions.request(verb, args))
                .as("%s with a flag given twice", verb)
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure ->
                                assertThat(failure.exitCode())
                                        .as("a usage error")
                                        .isEqualTo(Exit.USAGE));
    }

    /** Harm guarded: the refusal of a repeated flag must not refuse a call that names each once. */
    @Test
    void eachFlagGivenOnceIsTaken() throws Failure {
        final Lifecycle.Request request =
                LifecycleOptions.request(
                        "join",
                        List.of(
                                "--project",
                                "a",
                                "--person",
                                "p",
                                "--display",
                                "Ann",
                                "--reset",
                                "--token",
                                "--loopback-only"));

        assertThat(request.project()).as("the one project given").isEqualTo("a");
        assertThat(request)
                .as("the one display name given")
                .isInstanceOfSatisfying(
                        JoinService.Request.class,
                        join -> assertThat(join.display()).isEqualTo("Ann"));
    }
}
