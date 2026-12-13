package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The record every account reads beside a feature's lock: a removal names its holders from it, so a
 * record in another shape, unreadable to others or left half written misnames who holds.
 */
class HolderRecordTest {

    @TempDir Path dir;

    private HolderRecord record() {
        return new HolderRecord(
                dir,
                "matrix",
                "porelo-matrix",
                4242,
                123456789L,
                Instant.parse("2026-12-13T08:00:00.5Z"));
    }

    @Test
    @DisplayName(
            "The record has the fields Porelo's feature locks define, readable by every account")
    void theRecordHasTheContractsShape() throws Exception {
        final HolderRecord record = record();

        record.write("keeps 2 conversation rooms");

        final Path file = dir.resolve("porelo-matrix-4242-123456789.json");
        assertThat(record.path()).isEqualTo(file);
        final JsonNode node = new ObjectMapper().readTree(Files.readString(file));
        assertThat(node.properties())
                .as("exactly the record's fields")
                .extracting(java.util.Map.Entry::getKey)
                .containsExactlyInAnyOrder(
                        "version", "feature", "holder", "user", "pid", "start", "since", "why");
        assertThat(node.path("version").isInt() && node.path("version").asInt() == 1).isTrue();
        assertThat(node.path("feature").asText()).isEqualTo("matrix");
        assertThat(node.path("holder").asText()).isEqualTo("porelo-message-transport-matrix");
        assertThat(node.path("user").asText()).isEqualTo("porelo-matrix");
        assertThat(node.path("pid").asLong()).isEqualTo(4242);
        assertThat(node.path("start").asLong()).isEqualTo(123456789L);
        assertThat(node.path("since").asText())
                .as("UTC to the second, as the schema's pattern has it")
                .isEqualTo("2026-12-13T08:00:00Z");
        assertThat(node.path("why").asText()).isEqualTo("keeps 2 conversation rooms");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
                .as("every account reads the holders")
                .isEqualTo("rw-r--r--");
    }

    @Test
    @DisplayName(
            "A new reason replaces the record whole, under the same name, and leaves no other file")
    void aNewReasonReplacesTheRecord() throws Exception {
        final HolderRecord record = record();
        record.write("keeps 1 conversation room");

        record.write("keeps 3 conversation rooms");

        try (Stream<Path> files = Files.list(dir)) {
            assertThat(files)
                    .as("one record, no temporary file left")
                    .containsExactly(record.path());
        }
        assertThat(Files.readString(record.path())).contains("keeps 3 conversation rooms");
        record.remove();
        assertThat(record.path()).as("let go, the record is gone").doesNotExist();
        record.remove();
    }

    @Test
    @DisplayName("A reason that is not one line of at most 200 characters is refused")
    void aReasonIsOneShortLine() {
        final HolderRecord record = record();

        assertThatThrownBy(() -> record.write("two\nlines"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> record.write("x".repeat(201)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> record.write("")).isInstanceOf(IllegalArgumentException.class);
        assertThat(record.path()).doesNotExist();
    }

    @Test
    @DisplayName(
            "The start time is field 22 of stat, read past a name holding spaces and parentheses")
    void theStartTimeIsField22() throws Exception {
        final Path stat = dir.resolve("stat");
        // pid (comm) state, then fields 4 to 21 and 22: the start time.
        Files.writeString(
                stat,
                "4242 (a) b (c)) S 1 4242 4242 0 -1 4194560 100 0 0 0 1 2 0 0 20 0 1 0 987654 0 0\n");

        assertThat(HolderRecord.startTicks(stat)).isEqualTo(987654L);
        assertThat(HolderRecord.startTicks(Path.of("/proc/self/stat")))
                .as("this process")
                .isPositive();
    }
}
