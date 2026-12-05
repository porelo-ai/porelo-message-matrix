package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** File-tree validation through restore. */
class FileTreesTest extends KeepFixture {

    @Test
    @DisplayName(
            "restore refuses a copy holding a link, which could reach past it, and makes nothing")
    void restoreRefusesALink() throws Exception {
        final Path copy = copy("8008");
        Files.createSymbolicLink(
                copy.resolve("database/private/3/OPTIONS"), Path.of("/etc/passwd"));

        assertThatThrownBy(() -> restore(copy, unit))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG));
        assertThat(conf()).as("no settings written").doesNotExist();
        assertNothingMade();
    }
}
