package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm guarded: a collector that is gone or never answers changes what a verb answers, prints a
 * stack trace where Porelo reads, or keeps a poll from ending. The library itself runs here; each
 * case names an address of its own, so no test reaches a collector of the machine.
 */
class VerbWithoutCollectorTest {

    /** Far above the half second the end may take, far below the exporter's own ten. */
    private static final Duration BOUND = Duration.ofSeconds(5);

    @TempDir private Path dir;

    private Path message;

    private Path signature;

    private record Run(int exit, String out, List<String> err, Duration took) {}

    @BeforeEach
    void files() throws Exception {
        message = Files.writeString(dir.resolve("message"), "hello");
        signature = Files.writeString(dir.resolve("signature"), "signed");
    }

    /** One message sent, answered {@code status}, with {@code settings} beside the usual ones. */
    private Run send(final int status, final Map<String, String> settings) throws Exception {
        final var out = new ByteArrayOutputStream();
        final var err = new ByteArrayOutputStream();
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            for (int i = 0; i < 5; i++) {
                homeserver.answer(status, "{\"event_id\":\"$e\",\"error\":\"no\"}");
            }
            final Map<String, String> given = new HashMap<>(settings);
            given.put("XDG_STATE_HOME", dir.toString());
            given.put(Config.HOMESERVER, homeserver.url());
            given.put(Config.ACCESS_TOKEN, "t");
            final long begun = System.nanoTime();
            final int exit =
                    Main.run(
                            new String[] {
                                "send", message.toString(), signature.toString(), "--to", "!r:x"
                            },
                            given,
                            new ByteArrayInputStream(new byte[0]),
                            new PrintStream(out, true, StandardCharsets.UTF_8),
                            new PrintStream(err, true, StandardCharsets.UTF_8),
                            VerbTelemetry.Opener.PROCESS);
            return new Run(
                    exit,
                    out.toString(StandardCharsets.UTF_8),
                    // The stand-in's port differs from run to run.
                    err.toString(StandardCharsets.UTF_8)
                            .replace(homeserver.url(), "<homeserver>")
                            .lines()
                            .toList(),
                    Duration.ofNanos(System.nanoTime() - begun));
        }
    }

    private Run off(final int status) throws Exception {
        final Run off = send(status, Map.of("OTEL_SDK_DISABLED", "true"));
        assertThat(off.exit() == Exit.OK).as("a run without telemetry").isEqualTo(status == 200);
        assertThat(off.out().isEmpty()).as("its answer is missing").isEqualTo(status != 200);
        return off;
    }

    @Test
    @Timeout(60)
    void aDeadAddressAddsOneLineAndNothingElse() throws Exception {
        final int port;
        try (ServerSocket gone = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = gone.getLocalPort();
        }
        for (final int status : List.of(200, 403)) {
            final Run off = off(status);
            final Run dead =
                    send(status, Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:" + port));
            assertThat(dead.exit()).as("the exit code at %s", status).isEqualTo(off.exit());
            assertThat(dead.out()).as("stdout at %s", status).isEqualTo(off.out());
            assertThat(dead.err())
                    .as("stderr at %s holds what it held", status)
                    .containsAll(off.err())
                    .hasSize(off.err().size() + 1);
        }
    }

    @Test
    @Timeout(60)
    void aCollectorThatNeverAnswersOnlyDelaysTheEndWithinItsBound() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            for (final int status : List.of(200, 403)) {
                final Run off = off(status);
                final Run kept =
                        send(
                                status,
                                Map.of(
                                        "OTEL_EXPORTER_OTLP_ENDPOINT",
                                        "http://127.0.0.1:" + silent.getLocalPort()));
                assertThat(kept.took()).as("the time at %s", status).isLessThan(BOUND);
                assertThat(kept.exit()).as("the exit code at %s", status).isEqualTo(off.exit());
                assertThat(kept.out()).as("stdout at %s", status).isEqualTo(off.out());
                assertThat(kept.err())
                        .as("stderr at %s, without a stack trace", status)
                        .isEqualTo(off.err());
            }
            silent.setSoTimeout(1000);
            assertThat(silent.accept()).as("the collector was asked").isNotNull();
        }
    }
}
