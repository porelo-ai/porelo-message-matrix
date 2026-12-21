package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Where the homeserver's configuration lies. */
class HomeserverConfTest {

    @Test
    @DisplayName("The configuration directory follows XDG_CONFIG_HOME, else HOME")
    void directory() throws Failure {
        assertThat(HomeserverConf.directory(Map.of("XDG_CONFIG_HOME", "/c", "HOME", "/h")))
                .isEqualTo(Path.of("/c/porelo/matrix"));
        assertThat(HomeserverConf.directory(Map.of("HOME", "/h")))
                .isEqualTo(Path.of("/h/.config/porelo/matrix"));
    }
}
