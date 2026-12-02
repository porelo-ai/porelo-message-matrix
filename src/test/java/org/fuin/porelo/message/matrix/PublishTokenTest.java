package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs {@code artifactory.sh}'s login, upload and REST call against a stand-in for {@code curl}, as
 * a Publish step does, traced. The token must reach curl, and nothing else: no file, no argument,
 * no line of the trace. Self-contained, so the same test can stand beside every copy of the helper.
 */
class PublishTokenTest {

    private static final String TOKEN = "tok-3f9c1e7a-never-on-disk";

    private static final String INDEX = "Filename: pool/main/p/porelo-message-matrix/a.deb\n";

    /** Records its arguments, and whether the config it was handed carries the token. */
    private static final String CURL =
            """
            #!/bin/bash
            printf '%s\\n' "$*" >> "$HOME/argv"
            echo called >> "$HOME/calls"
            config=""
            prev=""
            for a in "$@"; do
                [ "$prev" = "-K" ] && config="$a"
                prev="$a"
            done
            if [ "$config" = "-" ]; then
                if grep -qF "Authorization: Bearer $JF_ACCESS_TOKEN" -; then
                    echo stdin-token >> "$HOME/auth"
                else
                    echo stdin-without-token >> "$HOME/auth"
                fi
            elif [ -n "$config" ]; then
                echo "file:$config" >> "$HOME/auth"
            else
                echo none >> "$HOME/auth"
            fi
            if [ -f "$HOME/fail" ]; then
                left=$(($(cat "$HOME/fail") - 1))
                [ "$left" -gt 0 ] && echo "$left" > "$HOME/fail" || rm "$HOME/fail"
                exit 7
            fi
            while [ $# -gt 0 ]; do
                if [ "$1" = -o ] && [ -f "$HOME/serve" ]; then cp "$HOME/serve" "$2"; fi
                shift
            done
            """;

    @Test
    void theTokenReachesCurlOnStandardInputAndTouchesNoFile(@TempDir final Path dir)
            throws Exception {

        final Path runnerTemp = Files.createDirectories(dir.resolve("runner-temp"));
        Files.writeString(dir.resolve("package.deb"), "bytes");

        final Result run =
                run(
                        dir,
                        """
                        set -x
                        . .github/scripts/artifactory.sh
                        art_login
                        art_put package.deb porelo-dist-deb/pool/ "deb.distribution=snapshots"
                        art_api GET /api/storage/porelo-dist-deb
                        """,
                        Map.of(
                                "RUNNER_TEMP", runnerTemp.toString(),
                                "TMPDIR", runnerTemp.toString(),
                                "JF_ACCESS_TOKEN", TOKEN));

        assertThat(run.exit()).as("exit of the helper's calls:%n%s", run.output()).isZero();
        assertThat(Files.readAllLines(dir.resolve("auth")))
                .as("how each curl call got its credentials: on standard input, with the token")
                .containsExactly("stdin-token", "stdin-token");
        assertThat(Files.readString(dir.resolve("argv")))
                .as("curl's arguments, which /proc/<pid>/cmdline shows")
                .doesNotContain(TOKEN);
        assertThat(run.output()).as("the traced output of the step").doesNotContain(TOKEN);
        assertThat(filesHolding(dir))
                .as("files under the step's directory, RUNNER_TEMP included, that hold the token")
                .isEmpty();
    }

    @Test
    void aMissingTokenIsRefusedBeforeAnyCall(@TempDir final Path dir) throws Exception {

        final Result run =
                run(
                        dir,
                        """
                        . .github/scripts/artifactory.sh
                        art_login
                        art_api GET /api/storage/porelo-dist-deb
                        """,
                        Map.of());

        assertThat(run.exit()).as("exit without a token:%n%s", run.output()).isNotZero();
        assertThat(run.output()).as("what the step says").contains("JF_ACCESS_TOKEN is not set");
        assertThat(dir.resolve("calls")).as("curl calls without a token").doesNotExist();
    }

    @Test
    void anUploadThatFailsIsTriedAgainWithTheToken(@TempDir final Path dir) throws Exception {

        Files.writeString(dir.resolve("package.deb"), "bytes");
        Files.writeString(dir.resolve("fail"), "2\n");
        final Result run =
                run(
                        dir,
                        """
                        . .github/scripts/artifactory.sh
                        art_login
                        art_put package.deb porelo-dist-deb/pool/
                        """,
                        Map.of("JF_ACCESS_TOKEN", TOKEN));

        assertThat(run.exit()).as("exit after two failures:%n%s", run.output()).isZero();
        assertThat(Files.readAllLines(dir.resolve("auth")))
                .as("every attempt carries the token on standard input")
                .containsExactly("stdin-token", "stdin-token", "stdin-token");
    }

    @Test
    void anIndexThatCannotBeReadRefusesTheRelease(@TempDir final Path dir) throws Exception {

        Files.writeString(dir.resolve("fail"), "1000\n");
        final Result run =
                run(
                        dir,
                        """
                        . .github/scripts/artifactory.sh
                        dpkg-deb() { echo porelo-message-matrix; }
                        art_unreleased index target/package.deb
                        echo reached
                        """,
                        Map.of());

        assertThat(run.exit()).as("exit without an index:%n%s", run.output()).isNotZero();
        assertThat(run.output()).as("the step ends there").doesNotContain("reached");
        assertThat(run.output()).as("what the step says").contains("the releases index failed");
        assertThat(Files.readAllLines(dir.resolve("calls"))).as("every attempt made").hasSize(8);
        assertThat(Files.readAllLines(dir.resolve("auth")))
                .as("a public index is read without the token")
                .containsOnly("none");
    }

    @Test
    void aPackageTheIndexNamesIsRefused(@TempDir final Path dir) throws Exception {

        Files.writeString(dir.resolve("serve"), INDEX);
        final Result run =
                run(
                        dir,
                        """
                        . .github/scripts/artifactory.sh
                        dpkg-deb() { echo porelo-message-matrix; }
                        art_unreleased index target/b.deb target/a.deb
                        echo reached
                        """,
                        Map.of());

        assertThat(run.exit()).as("exit for a released package:%n%s", run.output()).isNotZero();
        assertThat(run.output())
                .as("what the step says")
                .contains("a.deb is released already")
                .doesNotContain("reached");
    }

    @Test
    void aPackageTheIndexDoesNotNamePasses(@TempDir final Path dir) throws Exception {

        Files.writeString(dir.resolve("serve"), INDEX);
        Files.writeString(dir.resolve("fail"), "1\n");
        final Result run =
                run(
                        dir,
                        """
                        . .github/scripts/artifactory.sh
                        dpkg-deb() { echo porelo-message-matrix; }
                        art_unreleased index target/b.deb
                        """,
                        Map.of());

        assertThat(run.exit()).as("exit for a new package:%n%s", run.output()).isZero();
        assertThat(Files.readString(dir.resolve("argv")))
                .as("where the index is read")
                .contains("/artifactory/porelo-dist-deb/dists/releases/main/binary-amd64/Packages");
    }

    @Test
    void anAnswerWithoutAnIndexRefusesTheRelease(@TempDir final Path dir) throws Exception {

        final Result run =
                run(
                        dir,
                        """
                        . .github/scripts/artifactory.sh
                        dpkg-deb() { echo porelo-message-matrix; }
                        art_unreleased index target/b.deb
                        """,
                        Map.of());

        assertThat(run.exit()).as("exit for an empty answer:%n%s", run.output()).isNotZero();
        assertThat(run.output()).as("what the step says").contains("the releases index is empty");
    }

    private record Result(int exit, String output) {}

    /** Runs the script with bash -e in a directory holding the helper and the stand-in curl. */
    private static Result run(final Path dir, final String script, final Map<String, String> env)
            throws IOException, InterruptedException {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        final Path curl = bin.resolve("curl");
        Files.writeString(curl, CURL);
        Files.setPosixFilePermissions(curl, PosixFilePermissions.fromString("rwx------"));
        final Path scripts = Files.createDirectories(dir.resolve(".github/scripts"));
        Files.copy(Path.of(".github/scripts/artifactory.sh"), scripts.resolve("artifactory.sh"));
        final Path shared = Files.createDirectories(dir.resolve(".github/actions/porelo-fetch"));
        Files.copy(Path.of(".github/actions/porelo-fetch/pinned.sh"), shared.resolve("pinned.sh"));
        final Path sleep = bin.resolve("sleep");
        Files.writeString(sleep, "#!/bin/bash\n");
        Files.setPosixFilePermissions(sleep, PosixFilePermissions.fromString("rwx------"));
        final Path step = dir.resolve("step.sh");
        Files.writeString(step, script);
        final Path out = dir.resolve("step.out");
        final ProcessBuilder builder =
                new ProcessBuilder(
                                "bash",
                                "--noprofile",
                                "--norc",
                                "-euo",
                                "pipefail",
                                step.toString())
                        .directory(dir.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(out.toFile());
        builder.environment().clear();
        builder.environment()
                .put("PATH", bin + ":" + System.getenv().getOrDefault("PATH", "/usr/bin:/bin"));
        builder.environment().put("HOME", dir.toString());
        builder.environment().put("LC_ALL", "C");
        builder.environment().put("JF_URL", "https://artifactory.invalid");
        builder.environment().putAll(env);
        final Process process = builder.start();
        final boolean ended = process.waitFor(30, TimeUnit.SECONDS);
        if (!ended) {
            process.destroyForcibly();
        }
        assertThat(ended).as("the step ended within 30 s").isTrue();
        final String output = Files.readString(out);
        Files.delete(out);
        Files.delete(step);
        return new Result(process.exitValue(), output);
    }

    private static List<Path> filesHolding(final Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile)
                    .filter(
                            f -> {
                                try {
                                    return new String(Files.readAllBytes(f), StandardCharsets.UTF_8)
                                            .contains(TOKEN);
                                } catch (IOException ex) {
                                    throw new IllegalStateException(ex);
                                }
                            })
                    .toList();
        }
    }
}
