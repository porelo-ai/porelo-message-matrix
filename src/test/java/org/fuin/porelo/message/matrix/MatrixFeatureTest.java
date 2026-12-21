package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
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
                gate
                        ? "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8009\n"
                        : "PORELO_MATRIX_PORT=8008\n");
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
                        "setup", "enroll", "retire", "join", "part", "clear", "members", "close",
                        "expel", "backup", "restore");
        assertThat(MatrixFeature.HOLD_FIRST)
                .as("the verbs that bring rooms back")
                .containsExactly("restore");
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

        assertThatThrownBy(() -> MatrixFeature.guard("setup", env))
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
            "A verb that brings rooms back does not start when no holder answers: 69, nothing changed")
    void noHolderNoRoom() throws Exception {
        final Map<String, String> env = gated(true);

        assertThatThrownBy(() -> MatrixFeature.before("restore", env))
                .isInstanceOfSatisfying(
                        Failure.class, f -> assertThat(f.exitCode()).as("69").isEqualTo(69))
                .hasMessageContaining("holder does not answer");
        assertThatThrownBy(() -> MatrixFeature.hold(env))
                .as("nor is a conversation's room made")
                .isInstanceOfSatisfying(
                        Failure.class, f -> assertThat(f.exitCode()).as("69").isEqualTo(69));
    }

    /** Harm guarded: a conversation's room is made while nothing holds the feature. */
    @Test
    @DisplayName("Behind the gate, a room is made only once the holder says it holds")
    void aRoomIsMadeOnlyOnceTheHolderHolds() throws Exception {
        final Map<String, String> env = gated(true);
        try (StandInHolder holder = new StandInHolder(env, "{\"held\":true}")) {
            MatrixFeature.hold(env);

            assertThat(holder.requests()).as("asked to hold").containsExactly("hold");
        }
    }

    /** Harm guarded: a restore brings rooms back that nothing holds. */
    @Test
    @DisplayName("A restore asks the holder to hold before it changes anything")
    void aRestoreIsHeldFirst() throws Exception {
        final Map<String, String> env = gated(true);
        try (StandInHolder holder = new StandInHolder(env, "{\"held\":true}")) {
            MatrixFeature.before("restore", env);
            MatrixFeature.before("setup", env);

            assertThat(holder.requests())
                    .as("restore asks once, setup not at all")
                    .containsExactly("hold");
        }
    }

    /** Harm guarded: a room is made on a holder's answer that it does not hold. */
    @Test
    @DisplayName("A holder that answers it does not hold refuses the room with its reason: 69")
    void aHolderThatDoesNotHoldRefusesTheRoom() throws Exception {
        final Map<String, String> env = gated(true);
        final String refused = "{\"held\":false,\"error\":\"matrix is being taken out\"}";
        try (StandInHolder holder = new StandInHolder(env, refused)) {
            assertThatThrownBy(() -> MatrixFeature.hold(env))
                    .isInstanceOfSatisfying(
                            Failure.class, f -> assertThat(f.exitCode()).as("69").isEqualTo(69))
                    .hasMessageContaining("does not hold matrix")
                    .hasMessageContaining("matrix is being taken out")
                    .hasMessageContaining("nothing was changed");
            assertThat(holder.requests()).containsExactly("hold");
        }
    }

    /**
     * Harm guarded: an account with no homeserver behind the gate waits for a holder it has not.
     */
    @Test
    @DisplayName("Where no homeserver stands behind the gate, no holder is asked")
    void withoutTheGateNoHolderIsAsked() throws Exception {
        final Map<String, String> env = gated(false);

        // No holder listens: asking one would fail with 69.
        MatrixFeature.hold(env);
        MatrixFeature.before("restore", env);
    }

    /**
     * Harm guarded: a verb holds the feature and acts on a homeserver that every local account
     * reaches past the gate over the loopback port left open beside it.
     */
    @Test
    @DisplayName("Where the gate leaves the loopback port open, a guarded verb is refused: 78")
    void anOpenPortRefusesTheVerb() throws Exception {
        final Map<String, String> env = gated(true);
        Files.writeString(
                HomeserverConf.directory(env).resolve("homeserver.conf"),
                "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8008\n");
        Files.createFile(dir.resolve("matrix.lock"));

        for (final String verb : List.of("setup", "restore")) {
            assertThatThrownBy(() -> MatrixFeature.guard(verb, env))
                    .as(verb)
                    .isInstanceOfSatisfying(
                            Failure.class, f -> assertThat(f.exitCode()).as("78").isEqualTo(78))
                    .hasMessage(Expel.OPEN_PORT);
        }
        assertThatThrownBy(() -> MatrixFeature.hold(env))
                .isInstanceOfSatisfying(
                        Failure.class, f -> assertThat(f.exitCode()).as("78").isEqualTo(78));
    }

    /**
     * A holder on the socket {@link Hold#socket} names: answers each request with {@code answer}
     * and keeps the requests it read.
     */
    private static final class StandInHolder implements AutoCloseable {
        private final ServerSocketChannel server;
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private final Thread worker;

        StandInHolder(final Map<String, String> env, final String answer) throws Exception {
            final Path socket = Hold.socket(env);
            Files.createDirectories(socket.getParent());
            server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            server.bind(UnixDomainSocketAddress.of(socket));
            worker = Thread.ofVirtual().start(() -> serve(answer));
        }

        private void serve(final String answer) {
            try {
                for (; ; ) {
                    try (SocketChannel connection = server.accept()) {
                        final BufferedReader in =
                                new BufferedReader(
                                        new InputStreamReader(
                                                Channels.newInputStream(connection),
                                                StandardCharsets.UTF_8));
                        requests.add(String.valueOf(in.readLine()));
                        Channels.newOutputStream(connection)
                                .write((answer + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                }
            } catch (final IOException closed) {
                // Closed at the test's end.
            }
        }

        List<String> requests() {
            return requests;
        }

        @Override
        public void close() throws Exception {
            server.close();
            worker.join(5_000);
        }
    }
}
