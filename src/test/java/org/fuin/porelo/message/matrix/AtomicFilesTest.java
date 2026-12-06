package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A file written whole or not at all, so a reader never sees half of it. */
class AtomicFilesTest {

    @TempDir private Path dir;

    @Test
    @DisplayName("A file already there is replaced whole, and no temporary file stays behind")
    void replacesTheTargetWhole() throws Exception {
        final Path target = dir.resolve("message");
        Files.writeString(target, "an older and longer text");

        AtomicFiles.writeAtomically(target, "new".getBytes(StandardCharsets.UTF_8), dir);

        assertThat(Files.readString(target))
                .as("the target holds only the new bytes")
                .isEqualTo("new");
        assertThat(names())
                .as("only the target is left in the directory")
                .containsExactly("message");
    }

    @Test
    @DisplayName("When the target cannot be written, it fails temporarily and names the target")
    void failsTemporarilyNamingTheTarget() throws Exception {
        final Path target = dir.resolve("occupied");
        Files.createDirectory(target);

        assertThatThrownBy(
                        () ->
                                AtomicFiles.writeAtomically(
                                        target, "x".getBytes(StandardCharsets.UTF_8), dir))
                .as("a directory cannot be replaced by a file")
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> {
                            assertThat(failure.exitCode())
                                    .as("Porelo tries again later")
                                    .isEqualTo(Exit.TEMPORARY);
                            assertThat(failure.getMessage())
                                    .as("the person learns what could not be written")
                                    .contains("cannot write " + target);
                        });
        assertThat(target).as("the target is left as it was").isDirectory();
        assertThat(names())
                .as("no temporary file left behind, which no later write would remove")
                .containsExactly("occupied");
    }

    @Test
    @DisplayName("A directory under the temporary file's name is left as it was")
    void aDirectoryUnderTheTemporaryNameIsKept() throws Exception {
        final Path placed = Files.createDirectories(dir.resolve(".message.part"));
        Files.writeString(placed.resolve("inside"), "kept");

        assertThatThrownBy(
                        () ->
                                AtomicFiles.writeAtomically(
                                        dir.resolve("message"),
                                        "x".getBytes(StandardCharsets.UTF_8),
                                        dir))
                .as("nothing can be written where a directory stands")
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure ->
                                assertThat(failure.exitCode())
                                        .as("Porelo tries again later")
                                        .isEqualTo(Exit.TEMPORARY));
        assertThat(placed).as("the directory placed there").isDirectory();
        assertThat(placed.resolve("inside"))
                .as("what stood there is not deleted")
                .hasContent("kept");
    }

    private List<String> names() throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }
}
