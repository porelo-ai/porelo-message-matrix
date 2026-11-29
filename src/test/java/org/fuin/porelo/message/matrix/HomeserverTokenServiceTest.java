package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What the homeserver's unit finds prepared before every start, without the command line. */
class HomeserverTokenServiceTest {

    @TempDir private Path dir;

    /** The places as an account's environment names them, its runtime directory given or not. */
    private record Places(Path root, boolean gated, @Nullable Path runtimeDirectory)
            implements HomeserverTokenService.Places {

        @Override
        public Path backups() {
            return root.resolve("state/porelo/matrix/backups");
        }

        @Override
        public Path token() {
            return home().resolve("tokens").resolve(HomeserverToken.NAME);
        }

        @Override
        public Path home() {
            return root.resolve("config/porelo/matrix");
        }

        @Override
        public boolean gated() {
            return gated;
        }

        @Override
        public boolean namesRuntime() {
            return runtimeDirectory != null;
        }

        @Override
        public Path runtime() throws Failure {
            if (runtimeDirectory == null) {
                throw new Failure(Exit.CONFIG, "the gate needs an absolute XDG_RUNTIME_DIR");
            }
            return runtimeDirectory.resolve("porelo-matrix-gate");
        }
    }

    private Places places() {
        return new Places(dir, false, null);
    }

    private void prepare(final Places places) throws Failure {
        new HomeserverTokenService(places).prepare();
    }

    private Path token() {
        return places().token();
    }

    /** Harm guarded: a predictable registration token permits unauthorized account creation. */
    @Test
    void independentlyCreatedTokensAreDistinctAndNonzero() throws Exception {
        final Places other = new Places(dir.resolve("other"), false, null);
        prepare(places());
        prepare(other);
        final String first = Files.readString(token());
        final String second = Files.readString(other.token());
        final String zeros =
                java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        assertThat(first).as("the first token contains generated entropy").isNotEqualTo(zeros);
        assertThat(second).as("the second token contains generated entropy").isNotEqualTo(zeros);
        assertThat(second).as("separate installations do not share a token").isNotEqualTo(first);
    }

    @Test
    @DisplayName(
            "It makes the token once, readable by its owner alone, in a directory only its owner can enter")
    void makesTheToken() throws Exception {
        prepare(places());

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(token())))
                .isEqualTo("rw-------");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(token().getParent())))
                .isEqualTo("rwx------");
        assertThat(Files.readString(token(), StandardCharsets.US_ASCII))
                .matches("[A-Za-z0-9_-]{43}");
        final Path tlsEnv = places().home().resolve(HomeserverToken.TLS_ENV);
        assertThat(tlsEnv).as("the environment file the unit hands podman").isEmptyFile();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(tlsEnv)))
                .as("who may read tls.env")
                .isEqualTo("rw-------");
    }

    /** Harm guarded: behind the gate the homeserver listens on TCP, reachable past the gate. */
    @Test
    @DisplayName("Behind the gate the environment file names the homeserver's private socket")
    void behindTheGateTheEnvironmentNamesThePrivateSocket() throws Exception {
        final Places gated = new Places(dir, true, dir.resolve("runtime"));

        prepare(gated);

        assertThat(gated.home().resolve(HomeserverToken.TLS_ENV))
                .hasContent(
                        "TUWUNEL_UNIX_SOCKET_PATH=/gate/homeserver.sock\n"
                                + "TUWUNEL_UNIX_SOCKET_PERMS=600");
        assertThat(gated.runtime()).as("the socket's directory").isDirectory();
    }

    /** Harm guarded: a gate with nowhere for its socket starts a homeserver nobody can reach. */
    @Test
    @DisplayName("Behind the gate without a runtime directory it stops with 78")
    void behindTheGateWithoutARuntimeDirectoryItStops() {
        assertThatThrownBy(() -> prepare(new Places(dir, true, null)))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG))
                .hasMessageContaining("XDG_RUNTIME_DIR");
    }

    /**
     * Harm guarded: earlier TLS listener settings left in tls.env keep podman handing them to
     * Tuwunel on restart.
     */
    @Test
    @DisplayName("Earlier settings in tls.env are cleared to empty before start")
    void clearsEarlierTlsSettingsFromTlsEnv() throws Exception {
        final Path tlsEnv = places().home().resolve(HomeserverToken.TLS_ENV);
        Files.createDirectories(tlsEnv.getParent());
        Files.writeString(tlsEnv, "TUWUNEL_TLS_CERTS=/tls/server.crt\n", StandardCharsets.US_ASCII);

        prepare(places());

        assertThat(tlsEnv).as("tls.env is written empty before start").isEmptyFile();
    }

    @Test
    @DisplayName("An existing token is kept as it is, since Porelo may hold it")
    void keepsAnExistingToken() throws Exception {
        prepare(places());
        final String first = Files.readString(token(), StandardCharsets.US_ASCII);

        prepare(places());

        assertThat(Files.readString(token(), StandardCharsets.US_ASCII)).isEqualTo(first);
    }

    /**
     * Harm guarded: a start stopped between making the file and writing it leaves it empty; kept,
     * every later setup fails on it with 78 and the homeserver takes no registration, until
     * somebody removes it by hand.
     */
    @Test
    @DisplayName("An empty token file, left by a start stopped half-way, is made anew")
    void replacesAnEmptyToken() throws Exception {
        Files.createDirectories(
                token().getParent(),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Files.createFile(
                token(),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));

        prepare(places());

        assertThat(Files.readString(token(), StandardCharsets.US_ASCII))
                .as("the token")
                .matches("[A-Za-z0-9_-]{43}");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(token())))
                .as("who may read it")
                .isEqualTo("rw-------");
        try (var left = Files.list(token().getParent())) {
            assertThat(left.map(p -> p.getFileName().toString()).toList())
                    .as("what is left in the directory: no draft beside the token")
                    .containsExactly("registration-token");
        }
    }

    /**
     * Harm guarded: a token an earlier version kept beside the configuration, left there, is one
     * the unit no longer mounts; a new one made beside it would lock out Porelo, which holds the
     * old.
     */
    @Test
    @DisplayName("A token kept at the earlier place moves into its directory, the same token")
    void movesAnEarlierToken() throws Exception {
        final Path earlier = places().home().resolve("registration-token");
        Files.createDirectories(earlier.getParent());
        Files.writeString(earlier, "Q7", StandardCharsets.US_ASCII);
        Files.setPosixFilePermissions(earlier, PosixFilePermissions.fromString("rw-------"));

        prepare(places());

        assertThat(Files.readString(token(), StandardCharsets.US_ASCII)).isEqualTo("Q7");
        assertThat(earlier).doesNotExist();
    }

    @Test
    @DisplayName("A token others can read is refused with 78, not used")
    void refusesAReadableToken() throws Exception {
        prepare(places());
        Files.setPosixFilePermissions(token(), PosixFilePermissions.fromString("rw-r--r--"));

        assertThatThrownBy(() -> prepare(places()))
                .isInstanceOfSatisfying(
                        Failure.class,
                        failure -> assertThat(failure.exitCode()).isEqualTo(Exit.CONFIG))
                .hasMessageContaining("readable by more than its owner");
    }

    /** Harm guarded: missing or public mount directories expose credentials. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preparesPrivateMountDirectoriesBeforeStart(final boolean existing) throws Exception {
        final Places places = new Places(dir, false, dir.resolve("runtime"));
        final Path backups = places.backups();
        final Path runtime = places.runtime();
        if (existing) {
            for (final Path path : List.of(backups, runtime)) {
                Files.createDirectories(path);
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxrwxrwx"));
            }
        }

        prepare(places);

        for (final Path path : List.of(backups, runtime)) {
            assertThat(path).as("the unit can mount %s", path).isDirectory();
            assertThat(Files.getPosixFilePermissions(path))
                    .as("only the owner can enter %s", path)
                    .isEqualTo(PosixFilePermissions.fromString("rwx------"));
        }
    }

    /** Harm guarded: a public configuration directory exposes private credentials. */
    @Test
    void tightensAnExistingConfigurationDirectoryBeforeWritingTheEnvironment() throws Exception {
        final Path config = places().home();
        Files.createDirectories(config);
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rwxrwxrwx"));

        prepare(places());

        assertThat(Files.getPosixFilePermissions(config))
                .as("configuration directory is owner-only")
                .isEqualTo(PosixFilePermissions.fromString("rwx------"));
    }

    /** Harm guarded: the backups directory is made where the token could not be: half a start. */
    @Test
    @DisplayName("The backups directory comes first, so a token with nowhere to go fails after it")
    void theBackupsComeFirst() throws IOException {
        final Places places = places();
        final HomeserverTokenService.Places noHome =
                new HomeserverTokenService.Places() {
                    @Override
                    public Path backups() {
                        return places.backups();
                    }

                    @Override
                    public Path token() throws Failure {
                        throw new Failure(Exit.CONFIG, "nowhere for the token");
                    }

                    @Override
                    public Path home() {
                        return places.home();
                    }

                    @Override
                    public boolean gated() {
                        return false;
                    }

                    @Override
                    public boolean namesRuntime() {
                        return false;
                    }

                    @Override
                    public Path runtime() throws Failure {
                        return places.runtime();
                    }
                };

        assertThatThrownBy(() -> new HomeserverTokenService(noHome).prepare())
                .hasMessageContaining("nowhere for the token");
        assertThat(places.backups()).as("made before the token was looked for").isDirectory();
        assertThat(places.home().resolve(HomeserverToken.TLS_ENV))
                .as("nothing after the token")
                .doesNotExist();
    }
}
