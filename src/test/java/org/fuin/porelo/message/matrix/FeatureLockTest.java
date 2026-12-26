package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The shared feature lock against the {@code flock(1)} a removal uses: a lock the removal does not
 * see would let it take the homeserver out from under a conversation.
 */
class FeatureLockTest {

    @TempDir Path dir;

    /** Exit code of a removal's {@code flock -x -n} on {@code lock}, running a harmless command. */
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
    @DisplayName("A shared hold keeps a removal's exclusive flock out until it is let go")
    void aSharedHoldKeepsTheRemovalOut() throws Exception {
        final Path lock = Files.createFile(dir.resolve("matrix.lock"));

        try (FeatureLock held = FeatureLock.share(lock)) {
            assertThat(held.feature()).isEqualTo("matrix");
            assertThat(exclusiveTry(lock))
                    .as("a removal's flock -x -n fails while the feature is held")
                    .isEqualTo(1);
        }
        assertThat(exclusiveTry(lock)).as("let go, the removal takes the lock").isZero();
    }

    @Test
    @DisplayName("While a removal holds the lock exclusively, a hold is refused with 75 at once")
    void aRemovalInProgressRefusesWithoutWaiting() throws Exception {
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
            assertThat(ready).as("the test removal holds the lock").exists();

            final long before = System.nanoTime();
            assertThatThrownBy(() -> FeatureLock.share(lock))
                    .isInstanceOfSatisfying(
                            Failure.class,
                            f -> assertThat(f.exitCode()).as("75: being taken out").isEqualTo(75))
                    .hasMessageContaining("matrix is being taken out");
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before))
                    .as("refused without waiting for the removal")
                    .isLessThan(5_000);
        } finally {
            removal.descendants().forEach(ProcessHandle::destroy);
            removal.destroy();
            removal.waitFor(10, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("A missing lock file means the feature is not installed: 69, nothing made")
    void aMissingLockIsNotInstalled() {
        final Path lock = dir.resolve("matrix.lock");

        assertThatThrownBy(() -> FeatureLock.share(lock))
                .isInstanceOfSatisfying(
                        Failure.class, f -> assertThat(f.exitCode()).as("69").isEqualTo(69))
                .hasMessageContaining("matrix is not installed");
        assertThat(lock).as("a holder never makes a feature").doesNotExist();
    }

    @Test
    @DisplayName("A link in place of the lock file is refused, never followed")
    void aLinkIsNotTheLock() throws Exception {
        final Path real = Files.createFile(dir.resolve("elsewhere"));
        final Path lock = Files.createSymbolicLink(dir.resolve("matrix.lock"), real);

        assertThatThrownBy(() -> FeatureLock.share(lock))
                .isInstanceOfSatisfying(
                        Failure.class, f -> assertThat(f.exitCode()).as("69").isEqualTo(69))
                .as("open itself refuses the link, ELOOP, before anything is compared")
                .hasMessageContaining("open failed, errno 40");
        assertThat(exclusiveTry(real)).as("nothing held on the link's target").isZero();
    }

    @Test
    @DisplayName("Each processor's own O_NOFOLLOW is asked for: another's would follow a link")
    void eachProcessorHasItsOwnFlags() throws Exception {
        assertThat(FeatureLock.openFlags("amd64")).as("x86-64").isEqualTo(0x80000 | 0x20000);
        assertThat(FeatureLock.openFlags("aarch64")).as("arm64").isEqualTo(0x80000 | 0x8000);
    }

    @Test
    @DisplayName("On an unknown processor the lock is refused with 69, its flags never guessed")
    void anUnknownProcessorIsRefused() {
        assertThatThrownBy(() -> FeatureLock.openFlags("riscv64"))
                .isInstanceOfSatisfying(
                        Failure.class, f -> assertThat(f.exitCode()).as("69").isEqualTo(69))
                .hasMessageContaining("riscv64");
    }
}
