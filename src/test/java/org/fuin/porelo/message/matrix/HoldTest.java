package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The holder as the verbs reach it: asked to hold before a room is made, it holds before it
 * answers; asked to count after, it lets go only at a counted zero, so no room stands unheld while
 * a removal could run.
 */
class HoldTest {

    @TempDir Path dir;

    private final AtomicInteger rooms = new AtomicInteger();
    private volatile boolean unreachable;
    private final ByteArrayOutputStream said = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(said, true, StandardCharsets.UTF_8);
    private final java.util.concurrent.atomic.AtomicReference<Throwable> ended =
            new java.util.concurrent.atomic.AtomicReference<>();
    private Path lock;
    private Path socket;
    private Thread holder;

    @BeforeEach
    void start() throws Exception {
        Files.createDirectory(dir.resolve("matrix.d"));
        lock = Files.createFile(dir.resolve("matrix.lock"));
        socket = dir.resolve("run").resolve("hold.sock");
        Files.createDirectory(dir.resolve("run"));
        Files.setPosixFilePermissions(
                dir.resolve("run"),
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Holder held = new Holder(lock, Clock.systemUTC(), err);
        holder =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        Hold.serve(
                                                held,
                                                () -> {
                                                    if (unreachable) {
                                                        throw new Failure(
                                                                Exit.TEMPORARY,
                                                                "the homeserver is down");
                                                    }
                                                    return rooms.get();
                                                },
                                                socket,
                                                Duration.ofHours(1),
                                                err);
                                        held.close();
                                    } catch (final Failure | RuntimeException failure) {
                                        ended.set(failure);
                                    }
                                });
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!Files.exists(socket) && System.nanoTime() < until) {
            Thread.sleep(20);
        }
    }

    @AfterEach
    void stop() throws Exception {
        assertThat(holder.isAlive()).as("the holder still serves: %s", ended.get()).isTrue();
        holder.interrupt();
        holder.join(10_000);
        assertThat(ended.get()).as("the holder ended without a failure").isNull();
    }

    private static JsonNode ask(final Path socket, final String request) throws Exception {
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(socket));
            channel.write(ByteBuffer.wrap((request + "\n").getBytes(StandardCharsets.UTF_8)));
            final String line =
                    new BufferedReader(
                                    new InputStreamReader(
                                            Channels.newInputStream(channel),
                                            StandardCharsets.UTF_8))
                            .readLine();
            return MatrixClient.JSON.readTree(line);
        }
    }

    private static int exclusiveTry(final Path lock) throws Exception {
        final Process p =
                new ProcessBuilder("flock", "-x", "-n", lock.toString(), "echo", "marker")
                        .redirectErrorStream(true)
                        .start();
        p.getInputStream().readAllBytes();
        assertThat(p.waitFor(30, TimeUnit.SECONDS)).as("flock ends").isTrue();
        return p.exitValue();
    }

    @Test
    @DisplayName(
            "Asked to hold before a room is made, it holds before it answers, and a count lets go at zero")
    void holdBeforeARoomThenCount() throws Exception {
        assertThat(ask(socket, "recount").path("held").asBoolean())
                .as("no room counted, nothing held")
                .isFalse();
        assertThat(exclusiveTry(lock)).isZero();

        assertThat(ask(socket, "hold").path("held").asBoolean()).isTrue();
        assertThat(exclusiveTry(lock)).as("held before the room exists").isEqualTo(1);

        rooms.set(1);
        final JsonNode counted = ask(socket, "recount");
        assertThat(counted.path("rooms").asInt()).isEqualTo(1);
        assertThat(counted.path("held").asBoolean()).isTrue();

        rooms.set(0);
        assertThat(ask(socket, "recount").path("held").asBoolean()).isFalse();
        assertThat(exclusiveTry(lock)).as("a counted zero lets a removal go on").isZero();
    }

    @Test
    @DisplayName("A count that fails keeps the hold as it stands")
    void aFailedCountKeepsTheHold() throws Exception {
        assertThat(ask(socket, "hold").path("held").asBoolean()).isTrue();
        unreachable = true;

        final JsonNode answer = ask(socket, "recount");

        assertThat(answer.path("error").asText()).contains("the homeserver is down");
        assertThat(answer.path("held").asBoolean()).isTrue();
        assertThat(exclusiveTry(lock))
                .as("still held while the rooms cannot be counted")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("An unknown request changes nothing")
    void anUnknownRequestChangesNothing() throws Exception {
        assertThat(ask(socket, "release").path("error").asText()).isEqualTo("unknown request");
        assertThat(exclusiveTry(lock)).isZero();
    }

    /** Harm guarded: a client gone before its answer ends the holder, and its lock with it. */
    @Test
    @DisplayName(
            "A client that leaves before its answer ends nothing: the hold stays and serves on")
    void aClientThatLeavesEndsNothing() throws Exception {
        assertThat(ask(socket, "hold").path("held").asBoolean()).isTrue();
        rooms.set(1);

        try (SocketChannel gone = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            gone.connect(UnixDomainSocketAddress.of(socket));
            gone.write(ByteBuffer.wrap("hold\n".getBytes(StandardCharsets.UTF_8)));
        }
        Thread.sleep(200);

        assertThat(ask(socket, "recount").has("rooms")).as("still answering").isTrue();
        assertThat(exclusiveTry(lock)).as("still held: nothing counted zero").isEqualTo(1);
    }

    /** Harm guarded: a lock that cannot be checked at a count is passed over without a word. */
    @Test
    @DisplayName("A lock that cannot be checked at a count is said on the error output")
    void aLockThatCannotBeCheckedIsSaid() throws Exception {
        assertThat(ask(socket, "recount").path("held").asBoolean()).as("let go at zero").isFalse();
        Files.setPosixFilePermissions(
                lock, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        rooms.set(1);

        ask(socket, "recount");

        assertThat(said.toString(StandardCharsets.UTF_8))
                .as("the periodic count says it too, which has no client to answer")
                .contains("cannot check the lock of matrix");
    }

    /**
     * Harm guarded: the feature reads as held by rooms that outlast it, or a verb waits for no
     * holder.
     */
    @Test
    @DisplayName(
            "A homeserver that stood before the gate is held by nothing: its rooms outlast the feature")
    void anAdoptedHomeserverIsNotHeld() throws Exception {
        final Path config =
                Files.createDirectories(dir.resolve("adopted").resolve("porelo").resolve("matrix"));
        Files.writeString(
                config.resolve("homeserver.conf"),
                "PORELO_MATRIX_GATE=1\nPORELO_MATRIX_INNER_PORT=8008\n");
        final Map<String, String> env =
                Map.of(
                        "XDG_CONFIG_HOME",
                        dir.resolve("adopted").toString(),
                        "XDG_RUNTIME_DIR",
                        dir.resolve("adopted-run").toString());
        assertThatThrownBy(() -> Hold.run(List.of("--gate-only"), env, System.out, System.err))
                .as("systemd skips the unit")
                .isInstanceOfSatisfying(
                        Failure.class, failure -> assertThat(failure.exitCode()).isEqualTo(1));
        // No holder answers here, so asking one would refuse the verb.
        MatrixFeature.before("keep-room", env);
        MatrixFeature.after("clear", List.of(), env, true, System.err);
    }

    /** Harm guarded: a broken configuration makes systemd skip the holder without a failure. */
    @Test
    @DisplayName(
            "The unit's condition fails the unit on a configuration it cannot read, never skips it")
    void theConditionFailsOnABrokenConfiguration() throws Exception {
        final Map<String, String> env =
                Map.of("XDG_CONFIG_HOME", dir.resolve("config").toString(), "HOME", dir.toString());
        Files.createDirectories(HomeserverConf.directory(env).resolve("homeserver.conf"));

        assertThatThrownBy(() -> Hold.run(List.of("--gate-only"), env, System.out, err))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure ->
                                assertThat(failure.exitCode())
                                        .as("255 fails an ExecCondition; 1 to 254 skips it")
                                        .isEqualTo(255));
    }
}
