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
                Arguments.of("setup", conversation("--project", "a", "--project", "b")),
                Arguments.of("members", conversation("--project", "a", "--project", "a")),
                Arguments.of(
                        "enroll", conversation("--project", "a", "--task", "t", "--task", "u")),
                Arguments.of(
                        "retire", conversation("--project", "a", "--task", "t", "--project", "b")),
                Arguments.of(
                        "join", conversation("--project", "a", "--person", "p", "--person", "q")),
                Arguments.of(
                        "part", conversation("--person", "p", "--project", "a", "--person", "p")),
                Arguments.of("clear", List.of("--project", "a", "--project", "b")),
                Arguments.of(
                        "setup",
                        conversation("--project", "a", "--loopback-only", "--loopback-only")),
                Arguments.of("clear", List.of("--project", "a", "--login", "x", "--login", "y")),
                Arguments.of(
                        "setup",
                        List.of("--project", "a", "--conversation", "c", "--conversation", "d")),
                Arguments.of(
                        "enroll",
                        conversation(
                                "--project",
                                "a",
                                "--task",
                                "t",
                                "--display",
                                "A",
                                "--display",
                                "B")));
    }

    /** {@code args} within a conversation, so only the repeated flag is wrong. */
    private static List<String> conversation(final String... args) {
        final List<String> all = new java.util.ArrayList<>(List.of(args));
        all.addAll(List.of("--conversation", "c"));
        return all;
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
                        "enroll",
                        List.of(
                                "--project",
                                "a",
                                "--conversation",
                                "c",
                                "--task",
                                "t",
                                "--display",
                                "Ann",
                                "--login",
                                "bob",
                                "--loopback-only"));

        assertThat(request.project()).as("the one project given").isEqualTo("a");
        assertThat(request)
                .as("the one display name given")
                .isInstanceOfSatisfying(
                        ConversationService.Enroll.class,
                        enroll -> assertThat(enroll.display()).isEqualTo("Ann"));
    }

    /** Harm guarded: a conversation's verb acts on the project's room instead, or on no name. */
    @Test
    void aConversationIsTakenByEveryVerbButClear() throws Failure {
        for (final List<String> args :
                List.of(
                        List.of("setup"),
                        List.of("members"),
                        List.of("close"),
                        List.of("enroll", "--task", "porelo-a-t"),
                        List.of("retire", "--task", "porelo-a-t"),
                        List.of("join", "--person", "bob"),
                        List.of("part", "--person", "bob"))) {
            final List<String> rest = new java.util.ArrayList<>(args.subList(1, args.size()));
            rest.addAll(List.of("--project", "a", "--conversation", "plan-7"));
            assertThat(LifecycleOptions.request(args.getFirst(), rest))
                    .as("%s", args)
                    .isInstanceOfSatisfying(
                            ConversationService.Request.class,
                            request ->
                                    assertThat(request.conversation())
                                            .isEqualTo(new Conversation("a", "plan-7")));
        }
        for (final List<String> args :
                List.of(
                        List.of("clear", "--project", "a", "--conversation", "plan-7"),
                        List.of("close", "--project", "a"),
                        List.of("setup", "--project", "a", "--conversation", "a/b"),
                        List.of("setup", "--project", "a", "--conversation", "Plan"),
                        List.of(
                                "join",
                                "--project",
                                "a",
                                "--conversation",
                                "plan-7",
                                "--person",
                                "bob",
                                "--token"))) {
            assertThatThrownBy(
                            () ->
                                    LifecycleOptions.request(
                                            args.getFirst(), args.subList(1, args.size())))
                    .as("%s", args)
                    .isInstanceOfSatisfying(
                            Failure.class,
                            failure -> assertThat(failure.exitCode()).isEqualTo(Exit.USAGE));
        }
    }
}
