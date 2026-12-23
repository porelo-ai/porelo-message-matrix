package org.fuin.porelo.message.matrix;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm guarded: a verb's requests stand in no trace, a secret handed on stdin or an argument leaves
 * for a collector, or a verb that must stay unseen asks one.
 */
class VerbTelemetryTest {

    private static final String TRACE = "0af7651916cd43dd8448eb211c80319c";

    private static final String PARENT = "b7ad6b7169203331";

    @TempDir private Path dir;

    private final List<TelemetryInMemory> opened = new ArrayList<>();

    private final List<Map<String, String>> handed = new ArrayList<>();

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private final VerbTelemetry.Opener inMemory =
            (service, version, given, printed) -> {
                handed.add(given);
                final TelemetryInMemory telemetry =
                        TelemetryInMemory.process(service, version, given, printed);
                opened.add(telemetry);
                return telemetry;
            };

    private int run(final Map<String, String> given, final String stdin, final String... args) {
        return Main.run(
                args,
                given,
                new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                inMemory);
    }

    private Map<String, String> given() {
        final Map<String, String> given = new HashMap<>();
        given.put("TRACEPARENT", "00-" + TRACE + "-" + PARENT + "-01");
        given.put("XDG_STATE_HOME", dir.toString());
        return given;
    }

    private static String secrets(final String url, final String token) {
        return MatrixClient.JSON
                .createObjectNode()
                .<com.fasterxml.jackson.databind.node.ObjectNode>set(
                        "secrets",
                        MatrixClient.JSON
                                .createObjectNode()
                                .put(Config.HOMESERVER, url)
                                .put(Config.ACCESS_TOKEN, token))
                .toString();
    }

    @Test
    void aVerbsRequestsLieUnderItsSpanInTheCallersTrace() throws Exception {
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(200, "{\"user_id\":\"@relay:x\"}");
            assertThat(run(given(), secrets(homeserver.url(), "t"), "check"))
                    .as("the exit code")
                    .isZero();
        }
        final FinishedSpan verb = named("check");
        final FinishedSpan request = opened.getFirst().spans().getFirst();
        assertThat(opened.getFirst().spans()).as("the spans").hasSize(2);
        assertThat(verb.traceId()).as("the caller's trace").isEqualTo(TRACE);
        assertThat(verb.parentId()).as("the caller's span").isEqualTo(PARENT);
        assertThat(request.traceId()).as("the request's trace").isEqualTo(TRACE);
        assertThat(request.parentId()).as("the request's parent").isEqualTo(verb.spanId());
        assertThat(request.attributes())
                .as("the request")
                .containsEntry("url.template", "/_matrix/client/v3/account/whoami")
                .containsEntry("porelo.target", "matrix")
                .containsEntry("http.response.status_code", 200L);
        assertThat(verb.failed()).as("the verb's failure").isFalse();
        assertThat(verb.attributes())
                .as("the verb")
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("porelo.command", "check", "process.exit.code", 0L));
    }

    @Test
    void aFailedVerbSaysSoByAFixedWordAndNothingOfItsRequestLeaves() throws Exception {
        final Path message = Files.writeString(dir.resolve("message"), "planted-body");
        final Path signature = Files.writeString(dir.resolve("signature"), "planted-signature");
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            homeserver.answer(403, "{\"errcode\":\"M_FORBIDDEN\",\"error\":\"planted-error\"}");
            assertThat(
                            run(
                                    given(),
                                    secrets(homeserver.url(), "planted-token"),
                                    "send",
                                    message.toString(),
                                    signature.toString(),
                                    "--to",
                                    "!planted-room:x"))
                    .as("the exit code; stderr: %s", err.toString(StandardCharsets.UTF_8))
                    .isEqualTo(Exit.NOT_PERMITTED);
        }
        final FinishedSpan verb = named("send");
        assertThat(verb.failed()).as("the verb's failure").isTrue();
        assertThat(verb.attributes())
                .as("the verb")
                .containsEntry("error.type", "not_permitted")
                .containsEntry("process.exit.code", 77L);
        assertThat(everything())
                .as("all that would leave")
                .contains("send")
                .doesNotContain("planted");
        assertThat(err.toString(StandardCharsets.UTF_8))
                .as("what the person reads still says why")
                .contains("planted-error");
        assertThat(handed)
                .as("telemetry reads the environment as it was given, without stdin's secrets")
                .containsExactly(given());
    }

    @Test
    void anUnknownVerbIsNotNamed() {
        assertThat(run(given(), "", "planted-verb")).as("the exit code").isEqualTo(Exit.USAGE);
        assertThat(named("unknown").attributes())
                .as("the verb")
                .containsEntry("porelo.command", "unknown");
        assertThat(everything()).as("all that would leave").doesNotContain("planted");
    }

    /** Harm guarded: every poll of every account on the machine asks a collector for nothing. */
    @Test
    void anUnconfiguredPollAsksNobody() {
        assertThat(run(Map.of("XDG_STATE_HOME", dir.toString()), "", "poll", dir.toString()))
                .as("the exit code")
                .isEqualTo(Exit.CONFIG);
        assertThat(opened).as("telemetry opened").isEmpty();
    }

    /** Opened without running one: the gate's verbs reach the account's own homeserver. */
    @Test
    void theSilentVerbsAskNobody() {
        final Map<String, String> configured =
                Map.of(Config.HOMESERVER, "http://127.0.0.1:1", Config.ACCESS_TOKEN, "t");
        for (final List<String> run :
                List.of(
                        List.of("describe"),
                        List.of("settings"),
                        List.of("gate"),
                        List.of("gate", "--prepare"),
                        List.of("hold"),
                        List.of("room", "wait", "--room", "!r:x"))) {
            try (VerbTelemetry telemetry =
                    VerbTelemetry.open(
                            inMemory,
                            run.getFirst(),
                            run.subList(1, run.size()),
                            Map.of(),
                            configured,
                            new PrintStream(err))) {
                telemetry.ended(Exit.OK);
            }
            assertThat(opened).as("telemetry opened by %s", run).isEmpty();
        }
        for (final String verb : VerbTelemetry.VERBS) {
            VerbTelemetry.open(
                            inMemory, verb, List.of(), Map.of(), configured, new PrintStream(err))
                    .close();
        }
        assertThat(opened)
                .as("the search finds each verb that records")
                .hasSameSizeAs(VerbTelemetry.VERBS);
    }

    @Test
    void aVerbThatEndsUnexpectedlyFailed() {
        VerbTelemetry.open(inMemory, "backup", List.of(), Map.of(), Map.of(), new PrintStream(err))
                .close();
        assertThat(named("backup").attributes())
                .as("the verb")
                .containsEntry("error.type", "unexpected");
        assertThat(Observation.observer())
                .as("who is told after the verb")
                .isSameAs(org.fuin.porelo.forge.http.HttpObserver.NONE);
    }

    /** Harm guarded: a key the collector drops, so the figure is missing without a word. */
    @Test
    void everyKeyIsInTheOneList() throws Exception {
        aVerbsRequestsLieUnderItsSpanInTheCallersTrace();
        final Set<String> used =
                new HashSet<>(Set.of(VerbTelemetry.COMMAND, VerbTelemetry.EXIT_CODE, "error.type"));
        opened.forEach(
                telemetry ->
                        telemetry.spans().forEach(span -> used.addAll(span.attributes().keySet())));
        try (InputStream in = VerbTelemetryTest.class.getResourceAsStream("attribute-keys.txt")) {
            final List<String> list =
                    new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            assertThat(used).as("the keys used").hasSizeGreaterThan(5).isSubsetOf(list);
        }
    }

    @Test
    void onlyOneClassUsesTheLibrary() {
        final var classes =
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages("org.fuin.porelo.message.matrix");
        noClasses()
                .that()
                .haveNameNotMatching(VerbTelemetry.class.getName().replace(".", "\\.") + ".*")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("org.fuin.porelo.telemetry..")
                .because("what a verb records is decided in one place")
                .check(classes);
        assertThat(classes.get(VerbTelemetry.class).getDirectDependenciesFromSelf())
                .as("the search finds a known use")
                .anyMatch(
                        use ->
                                use.getTargetClass()
                                        .getPackageName()
                                        .equals("org.fuin.porelo.telemetry"));
    }

    @Test
    void theVersionIsTheBuilds() {
        assertThat(VerbTelemetry.version()).as("the version").matches("[0-9]+\\.[0-9]+\\.[0-9]+.*");
    }

    private FinishedSpan named(final String name) {
        return opened.stream()
                .flatMap(telemetry -> telemetry.spans().stream())
                .filter(span -> span.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private String everything() {
        return String.join(
                "\n",
                opened.stream()
                        .flatMap(
                                telemetry ->
                                        Stream.of(
                                                telemetry.spans(),
                                                telemetry.measures(),
                                                telemetry.lines()))
                        .map(Object::toString)
                        .toList());
    }
}
