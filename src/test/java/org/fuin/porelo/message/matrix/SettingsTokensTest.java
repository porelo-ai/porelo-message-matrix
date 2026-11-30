package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Maven on a forge's runner holds only a token that reads the registry, since a test on an
 * unreviewed branch can read whatever the step holds; the settings every build runs with take their
 * credentials from the environment and never name the token that writes.
 */
class SettingsTokensTest {

    private static final Path SETTINGS = Path.of("settings.xml");
    private static final String WRITING_TOKEN = "PORELO_PUBLISHER_TOKEN";
    private static final String READ_TOKEN = "PORELO_PACKAGES_READ_TOKEN";
    // Every value settings.xml takes from the environment: a misspelt or added one is seen here.
    private static final Pattern ENV_REFERENCE = Pattern.compile("\\$\\{env\\.([A-Za-z0-9_]+)}");

    // Prevents a token that can overwrite a snapshot from reaching a build an unreviewed branch
    // runs.
    @Test
    void theSettingsNeverNameTheWritingToken() throws IOException {
        final List<String> lines = Files.readAllLines(SETTINGS);
        final List<String> naming = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(WRITING_TOKEN)) {
                naming.add("settings.xml:" + (i + 1) + ": " + lines.get(i).strip());
            }
        }

        assertThat(lines).as("the lines of settings.xml").isNotEmpty();
        assertThat(naming).as("lines naming %s", WRITING_TOKEN).isEmpty();
    }

    // Prevents a misspelt value from sending a literal password, and a writing token from coming
    // in.
    @Test
    void theSettingsTakeExactlyTheirValuesFromTheEnvironment() throws IOException {
        final List<String> names = new ArrayList<>();
        final Matcher m = ENV_REFERENCE.matcher(Files.readString(SETTINGS));
        while (m.find()) {
            names.add(m.group(1));
        }

        assertThat(names)
                .as("what settings.xml reads from the environment")
                .containsExactly(
                        "OSS_SONATYPE_USERNAME",
                        "OSS_SONATYPE_TOKEN",
                        READ_TOKEN,
                        "MAVEN_SNAPSHOTS_URL",
                        "MAVEN_SNAPSHOTS_URL");
    }
}
