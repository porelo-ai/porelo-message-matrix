package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The verbs behind the gate as a removal of the feature meets them: a verb that ran while the
 * homeserver is taken out could make a room nothing holds, or act on a homeserver going away.
 */
class MatrixFeatureTest {

    @TempDir Path dir;

    /** An environment whose homeserver is behind the gate, and its lock under the test's folder. */
    private Map<String, String> gated(final boolean gate) throws Exception {
        final Path config =
                Files.createDirectories(dir.resolve("config").resolve("porelo").resolve("matrix"));
        Files.writeString(
                config.resolve("homeserver.conf"),
                gate ? "PORELO_MATRIX_GATE=1\n" : "PORELO_MATRIX_PORT=8008\n");
        final Path runtime = Files.createDirectories(dir.resolve("run"));
        final Map<String, String> env = new HashMap<>();
        env.put("HOME", dir.toString());
        env.put("XDG_CONFIG_HOME", dir.resolve("config").toString());
        env.put("XDG_RUNTIME_DIR", runtime.toString());
        env.put(MatrixFeature.LOCK_VARIABLE, dir.resolve("matrix.lock").toString());
        return env;
    }

    @Test
    @DisplayName(
            "Every verb that reaches the homeserver behind the gate holds the feature, and only those")
    void theGuardedVerbsAreTheOnesThatReachTheHomeserver() {
        assertThat(MatrixFeature.GUARDED)
                .containsExactlyInAnyOrder(
                        "setup",
                        "enroll",
                        "retire",
                        "join",
                        "part",
                        "clear",
                        "members",
                        "close",
                        "expel",
                        "keep-room",
                        "drop-room",
                        "backup",
                        "restore");
        assertThat(MatrixFeature.HOLD_FIRST)
                .as("the verbs that can make a room or bring rooms back")
                .containsExactlyInAnyOrder("keep-room", "restore");
        assertThat(MatrixFeature.RECOUNT_AFTER)
                .containsExactlyInAnyOrder("keep-room", "drop-room", "restore", "clear");
    }

    @Test
    @DisplayName(
            "While a removal holds the lock, a guarded verb is refused with 75 before it starts")
    void aRemovalRefusesTheVerb() throws Exception {
        final Map<String, String> env = gated(true);
        final Path lock = Files.createFile(dir.resolve("matrix.lock"));
        final Path ready = dir.resolve("ready");
        final Process removal =
                new ProcessBuilder(
                                "flock",
                                "-x",
                                lock.toString(),
                                "sh",
                                "-c",
                                "touch \"$0\" && sleep 30",
                                ready.toString())
                        .start();
        try {
            final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!Files.exists(ready) && System.nanoTime() < until) {
                Thread.sleep(20);
            }
            assertThatThrownBy(() -> MatrixFeature.guard("setup", env))
                    .isInstanceOfSatisfying(
                            Failure.class, f -> assertThat(f.exitCode()).as("75").isEqualTo(75))
                    .hasMessageContaining("matrix is being taken out");
        } finally {
            final List<ProcessHandle> all =
                    java.util.stream.Stream.concat(
                                    removal.descendants(),
                                    java.util.stream.Stream.of(removal.toHandle()))
                            .toList();
            all.forEach(ProcessHandle::destroy);
            for (final ProcessHandle process : all) {
                process.onExit().get(10, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    @DisplayName("Behind the gate with no lock file, matrix is not installed: 69")
    void noLockIsNotInstalled() throws Exception {
        final Map<String, String> env = gated(true);

        assertThatThrownBy(() -> MatrixFeature.guard("keep-room", env))
                .isInstanceOfSatisfying(
                        Failure.class, f -> assertThat(f.exitCode()).as("69").isEqualTo(69));
    }

    @Test
    @DisplayName("An account's own homeserver and the verbs that never reach one hold nothing")
    void notGatedHoldsNothing() throws Exception {
        assertThat(MatrixFeature.guard("setup", gated(false))).as("own homeserver").isNull();
        assertThat(MatrixFeature.guard("send", gated(true))).as("send holds nothing").isNull();
        Files.createFile(dir.resolve("matrix.lock"));
        try (FeatureLock held = MatrixFeature.guard("members", gated(true))) {
            assertThat(held).as("held for the verb's run").isNotNull();
        }
    }

    @Test
    @DisplayName(
            "A verb that can make a room does not start when no holder answers: 69, nothing changed")
    void noHolderNoRoom() throws Exception {
        final Map<String, String> env = gated(true);

        assertThatThrownBy(() -> MatrixFeature.before("keep-room", env))
                .isInstanceOfSatisfying(
                        Failure.class, f -> assertThat(f.exitCode()).as("69").isEqualTo(69))
                .hasMessageContaining("holder does not answer");
    }
}
