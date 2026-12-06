package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The local homeserver's port: chosen once, kept in homeserver.conf. Starting the unit is measured
 * on the VM.
 */
class LocalHomeserverTest {

    @TempDir private Path dir;

    /**
     * Harm guarded: setup must not wait on a new port while the active unit keeps its old one, nor
     * read a token file the running unit, started by an earlier version, does not mount.
     */
    @Test
    @DisplayName(
            "An active unit is stopped before its start only when its port or its token file is not"
                    + " yet where it goes")
    void aNewPortStopsAnActiveUnitBeforeStartingIt() throws Exception {
        final Map<String, String> env = Map.of("XDG_CONFIG_HOME", dir.toString());
        final List<String> calls = new ArrayList<>();
        final Failure started = new Failure(Exit.TEMPORARY, "end the test before waiting for HTTP");
        final Unit unit =
                new Unit() {
                    @Override
                    public boolean installed() {
                        return true;
                    }

                    @Override
                    public boolean active() {
                        return true;
                    }

                    @Override
                    public String state() {
                        throw new AssertionError("startup diagnostics must not be reached");
                    }

                    @Override
                    public List<String> recentLog() {
                        throw new AssertionError("startup diagnostics must not be reached");
                    }

                    @Override
                    public void start() throws Failure {
                        calls.add("start");
                        throw started;
                    }

                    @Override
                    public void stop() throws Failure {
                        // The first scenario: nothing of the account's is there yet.
                        if (!Files.exists(HomeserverToken.directory(env))) {
                            assertThat(HomeserverConf.directory(env).resolve("homeserver.conf"))
                                    .as("the port is chosen only once the unit has let its own go")
                                    .doesNotExist();
                        }
                        calls.add("stop");
                    }

                    @Override
                    public boolean hasDatabase() {
                        throw new AssertionError("setup must not read the database");
                    }

                    @Override
                    public void removeDatabase() {
                        throw new AssertionError("setup must not remove the database");
                    }

                    @Override
                    public void signalBackup() {
                        throw new AssertionError("setup must not request a backup");
                    }

                    @Override
                    public Ran runOnce(
                            final List<String> args,
                            final Map<String, String> secrets,
                            final List<String> withheld) {
                        throw new AssertionError("setup must not run the homeserver directly");
                    }
                };
        assertThat(HomeserverConf.directory(env).resolve("homeserver.conf"))
                .as("the active unit started before its configuration existed")
                .doesNotExist();

        assertThatThrownBy(() -> LocalHomeserver.ensure(env, unit, System.err))
                .as("the stand-in ends setup at start, before the HTTP wait")
                .isSameAs(started);

        assertThat(calls)
                .as("the active unit must read the newly written port on its next start")
                .containsExactly("stop", "start");

        Files.createDirectories(HomeserverToken.directory(env));
        Files.writeString(HomeserverToken.file(env), "Q7\n");
        calls.clear();
        assertThatThrownBy(() -> LocalHomeserver.ensure(env, unit, System.err)).isSameAs(started);
        assertThat(calls)
                .as("with its port and token where they are, a running unit is left running")
                .containsExactly("start");

        Files.delete(HomeserverToken.file(env));
        calls.clear();
        assertThatThrownBy(() -> LocalHomeserver.ensure(env, unit, System.err)).isSameAs(started);
        assertThat(calls)
                .as("one an earlier version started mounts the token file; its next start moves it")
                .containsExactly("stop", "start");
    }
}
