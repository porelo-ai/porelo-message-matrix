package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Startup waits and bounded diagnostic selection. */
class ReadinessProbeTest extends StartupDiagnosticsFixture {

    /** Harm guarded: a slow start must not look hung or contaminate the JSON channel. */
    @Test
    void aSlowHomeserverReportsItsWaitWithoutWritingToStdout() throws Exception {
        final AdvancingClock clock = new AdvancingClock();
        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        final PrintStream original = System.out;
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            for (int second = 0; second < 25; second++) {
                homeserver.answer(503, "{}");
            }
            homeserver.answer(200, "{}");
            System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
            ReadinessProbe.awaitUp(
                    URI.create(homeserver.url()),
                    ReadinessProbe.START_TIMEOUT,
                    Map.of("XDG_CONFIG_HOME", dir.toString()),
                    new LoggedUnit(List.of(), "inactive"),
                    clock,
                    clock::nanoTime,
                    Duration.ofSeconds(10),
                    new PrintStream(stderr, true, StandardCharsets.UTF_8),
                    () -> clock.advance(Duration.ofSeconds(1)));
            assertThat(stderr.toString(StandardCharsets.UTF_8).lines().toList())
                    .as("the phase starts immediately and repeats after ten and twenty seconds")
                    .containsExactly(
                            "waiting for the homeserver on "
                                    + URI.create(homeserver.url()).getAuthority()
                                    + " (0 s of 180)",
                            "waiting for the homeserver on "
                                    + URI.create(homeserver.url()).getAuthority()
                                    + " (10 s of 180)",
                            "waiting for the homeserver on "
                                    + URI.create(homeserver.url()).getAuthority()
                                    + " (20 s of 180)");
            assertThat(homeserver.requests())
                    .as("the server answers successfully only after twenty-five simulated seconds")
                    .hasSize(26);
        } finally {
            System.setOut(original);
        }
        assertThat(stdout.toString(StandardCharsets.UTF_8))
                .as("waiting adds no text to the caller's JSON answer")
                .isEmpty();
    }

    /** Harm guarded: the injectable startup wait must filter every known credential on stderr. */
    @ParameterizedTest
    @ValueSource(strings = {"environment", "registration", "additional"})
    void startupProgressUsesTheSameSecretsOnTheTestablePath(final String source) throws Exception {
        final Map<String, String> env = new HashMap<>();
        env.put("XDG_CONFIG_HOME", dir.toString());
        if (source.equals("environment")) {
            env.put(Config.ADMIN_TOKEN, "orchard");
        }
        Files.createDirectories(HomeserverToken.directory(env));
        Files.writeString(
                HomeserverToken.file(env), source.equals("registration") ? "orchard\n" : "Q7\n");
        final AdvancingClock clock = new AdvancingClock();
        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        assertThatThrownBy(
                        () ->
                                ReadinessProbe.awaitUp(
                                        URI.create("http://orchard:1"),
                                        Duration.ZERO,
                                        env,
                                        new LoggedUnit(List.of(), "failed"),
                                        clock,
                                        clock::nanoTime,
                                        Duration.ofSeconds(10),
                                        new PrintStream(stderr, true, StandardCharsets.UTF_8),
                                        () -> {},
                                        source.equals("additional") ? "orchard" : ""))
                .as("the zero-duration startup wait fails without making a network request")
                .isInstanceOf(Failure.class);
        assertThat(stderr.toString(StandardCharsets.UTF_8).lines().toList())
                .as("all three sources of known secrets protect the progress stream")
                .containsExactly("the homeserver's last error was withheld: it held a secret");
    }

    /** Harm guarded: a timeout must leave an identifiable wait on stderr. */
    @Test
    void theLastProgressLineBeforeATimeoutNamesTheWait() throws Exception {
        final AdvancingClock clock = new AdvancingClock();
        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        try (FakeHomeserver homeserver = new FakeHomeserver()) {
            for (int second = 0; second < 3; second++) {
                homeserver.answer(503, "{\"errcode\":\"M_X\",\"error\":\"starting\"}", 5);
            }
            assertThatThrownBy(
                            () ->
                                    ReadinessProbe.awaitUp(
                                            URI.create(homeserver.url()),
                                            Duration.ofSeconds(3),
                                            Map.of("XDG_CONFIG_HOME", dir.toString()),
                                            new LoggedUnit(List.of(), "failed"),
                                            clock,
                                            clock::nanoTime,
                                            Duration.ofSeconds(10),
                                            new PrintStream(stderr, true, StandardCharsets.UTF_8),
                                            () -> clock.advance(Duration.ofSeconds(1))))
                    .as("the homeserver never becomes ready within the budget")
                    .isInstanceOf(Failure.class)
                    .hasMessageContaining("did not answer within 3 s")
                    .as("what the last try met")
                    .hasMessageContaining("503 M_X: starting, to wait 5 s");
            assertThat(stderr.toString(StandardCharsets.UTF_8).lines().toList().getLast())
                    .as("even a timeout shorter than the interval ends with the named wait")
                    .isEqualTo(
                            "waiting for the homeserver on "
                                    + URI.create(homeserver.url()).getAuthority()
                                    + " (3 s of 3)");
        }
    }

    /** Harm guarded: Porelo must receive the startup cause rather than shutdown noise. */
    @Test
    void theLastErrorPrecedesShutdownNoise() throws Exception {
        final String error = "Error: database directory cannot be created";
        final String stderr =
                startupError(
                        List.of(
                                "Error: an earlier failure",
                                error,
                                "2026-01-01 ERROR tuwunel: Critical error starting server: later"
                                        + " logged error",
                                "CreateIOUring failed: Function not implemented (errno=38)"),
                        "failed",
                        Map.of());

        assertThat(stderr.lines().toList())
                .as("the timeout stays before the cause alone on the last stderr line")
                .containsExactly(
                        "waiting for the homeserver on 127.0.0.1:1 (0 s of 0)",
                        Main.NAME
                                + " setup: the homeserver at http://127.0.0.1:1 did not answer"
                                + " within 0 s",
                        error);
    }

    /** Harm guarded: an ERROR level must remain diagnosable without the plain error summary. */
    @Test
    void theLastErrorLevelIsTheFallback() throws Exception {
        final String error =
                "2026-01-01 ERROR tuwunel: Critical error starting server: bad setting";
        final String stderr =
                startupError(
                        List.of(
                                "ERROR tuwunel: earlier failure",
                                error,
                                "INFO an ERROR_CODE is not an error level"),
                        "failed",
                        Map.of());

        assertThat(stderr.lines().toList().getLast())
                .as("the last ERROR level is used when no Error summary exists")
                .isEqualTo(error);
    }

    /**
     * Harm guarded: unavailable registration credentials must prevent reading a log for disclosure.
     */
    @Test
    void anUnreadableRegistrationTokenGivesOnlyTheUnitState() throws Exception {
        final String stderr =
                startupError(
                        Map.of("XDG_CONFIG_HOME", dir.toString()),
                        new LoggedUnit(List.of("Error: unseen-credential"), "failed"));

        assertThat(stderr.lines().toList().getLast())
                .as("an unreadable registration token allows only the unit state")
                .isEqualTo("the homeserver's unit is failed");
    }

    /** Harm guarded: a failed start without an error must still supply Porelo a useful cause. */
    @ParameterizedTest
    @ValueSource(strings = {"active", "failed", "inactive"})
    void theUnitStateExplainsAStartWithoutAnError(final String state) throws Exception {
        final String stderr =
                startupError(List.of("INFO startup", "INFO ERROR_CODE=0"), state, Map.of());

        assertThat(stderr.lines().toList().getLast())
                .as("the unit state is the cause when the log has no error")
                .isEqualTo("the homeserver's unit is " + state);
    }

    /** Harm guarded: parsing or filtering a slow log must not extend the diagnostic budget. */
    @Test
    void diagnosticsBoundSlowLogTraversal() throws Exception {
        final List<String> slow =
                new java.util.AbstractList<>() {
                    @Override
                    public int size() {
                        return 1;
                    }

                    @Override
                    public String get(final int index) {
                        try {
                            Thread.sleep(Duration.ofSeconds(30));
                        } catch (final InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return "Error: delayed cause";
                    }
                };
        assertTimeoutPreemptively(
                Duration.ofSeconds(5),
                () -> {
                    final String stderr = startupError(slow, "failed", Map.of());
                    assertThat(stderr.lines().toList().getLast())
                            .as("a diagnostic budget includes traversing the log before filtering")
                            .isEqualTo("the homeserver's unit is unknown");
                });
    }

    /**
     * Harm guarded: a port that takes the connection and never answers - another program on it, or
     * a homeserver hung while it starts - holds {@code setup}, and Porelo's task start with it,
     * without end.
     */
    @Test
    @DisplayName("A port that never answers ends the wait at its limit, with 75")
    void silentPortEndsTheWait() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            final List<Socket> held = new ArrayList<>();
            final Thread acceptor =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try {
                                            while (true) {
                                                held.add(silent.accept());
                                            }
                                        } catch (final IOException ex) {
                                            // closed
                                        }
                                    });
            final URI url = URI.create("http://127.0.0.1:" + silent.getLocalPort());

            final Failure failure =
                    assertTimeoutPreemptively(
                            Duration.ofSeconds(30),
                            () -> {
                                try {
                                    ReadinessProbe.awaitUp(url, Duration.ofSeconds(3), System.err);
                                    return null;
                                } catch (final Failure ex) {
                                    return ex;
                                }
                            });

            assertThat(failure).as("the end of the wait").isNotNull();
            assertThat(failure.exitCode()).as("its exit").isEqualTo(Exit.TEMPORARY);
            silent.close();
            acceptor.join();
            for (final Socket socket : held) {
                socket.close();
            }
        }
    }
}
