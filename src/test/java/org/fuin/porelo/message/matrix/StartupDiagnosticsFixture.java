package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;

/** Startup diagnostics with an isolated token file and stand-in unit. */
abstract class StartupDiagnosticsFixture {

    @TempDir Path dir;

    String startupError(
            final List<String> log,
            final String state,
            final Map<String, String> credentials,
            final String... secrets)
            throws Exception {
        final Map<String, String> env = new HashMap<>(credentials);
        env.put("XDG_CONFIG_HOME", dir.toString());
        Files.createDirectories(HomeserverToken.directory(env));
        Files.writeString(HomeserverToken.file(env), "Q7\n");
        return startupError(env, new LoggedUnit(log, state), secrets);
    }

    String startupError(final Map<String, String> env, final Unit unit, final String... secrets)
            throws Exception {
        final ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            ReadinessProbe.awaitUp(
                    URI.create("http://127.0.0.1:1"),
                    Duration.ZERO,
                    env,
                    unit,
                    new PrintStream(err, true, StandardCharsets.UTF_8),
                    secrets);
            throw new AssertionError("a homeserver with no time to answer must time out");
        } catch (final Failure failure) {
            final int exit =
                    Main.reportFailure(
                            "setup", failure, new PrintStream(err, true, StandardCharsets.UTF_8));
            assertThat(exit)
                    .as("the failed start keeps its temporary exit code")
                    .isEqualTo(Exit.TEMPORARY);
        }
        assertThat(err.toString(StandardCharsets.UTF_8).lines().toList())
                .as("the command stream receives the phase, failure, and startup cause")
                .hasSize(3);
        return err.toString(StandardCharsets.UTF_8);
    }

    /** A stopped unit whose startup log and state are observable without a machine service. */
    record LoggedUnit(List<String> recentLog, String state) implements Unit {
        @Override
        public boolean installed() {
            return true;
        }

        @Override
        public boolean active() {
            return "active".equals(state);
        }

        @Override
        public void start() {
            throw new AssertionError("the unit was already started");
        }

        @Override
        public void stop() {
            throw new AssertionError("diagnostics must not stop the unit");
        }

        @Override
        public boolean hasDatabase() {
            throw new AssertionError("diagnostics must not read the database");
        }

        @Override
        public void removeDatabase() {
            throw new AssertionError("diagnostics must not remove the database");
        }

        @Override
        public void signalBackup() {
            throw new AssertionError("diagnostics must not request a backup");
        }

        @Override
        public Ran runOnce(
                final List<String> args,
                final Map<String, String> secrets,
                final List<String> withheld) {
            throw new AssertionError("diagnostics must not run the homeserver");
        }
    }
}
