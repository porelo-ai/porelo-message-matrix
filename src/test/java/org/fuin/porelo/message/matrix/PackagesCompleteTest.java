package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs {@code packages-complete.sh}, the last look before the first upload. Harm: a channel that
 * holds a version for one architecture alone, or two versions of one run.
 */
class PackagesCompleteTest {

    private static final String TRANSPORT = "porelo-message-transport-matrix";
    private static final String HOMESERVER = "porelo-matrix-homeserver";

    /** Answers {@code dpkg-deb -f <file> <field>} from the file's own lines. */
    private static final String DPKG_DEB =
            """
            #!/bin/bash
            sed -n "s/^$3: //p" "$2"
            """;

    @TempDir Path dir;

    @BeforeEach
    void theSixPackagesOfARun() throws IOException {
        deb("amd64", TRANSPORT, "amd64", "1.2.3~snapshot.7");
        deb("arm64", TRANSPORT, "arm64", "1.2.3~snapshot.7");
        deb("amd64", HOMESERVER, "all", "1.2.3~snapshot.7");
        rpm("amd64", TRANSPORT, "x86_64", "1.2.3-snapshot.7");
        rpm("arm64", TRANSPORT, "aarch64", "1.2.3-snapshot.7");
        rpm("amd64", HOMESERVER, "noarch", "1.2.3-snapshot.7");
    }

    @Test
    void theWholeSetPasses() throws Exception {
        assertThat(check()).as("both architectures at one version").startsWith("0 six packages");
    }

    @Test
    void aMissingArm64DebIsRefused() throws Exception {
        Files.delete(debPath("arm64", TRANSPORT, "arm64", "1.2.3~snapshot.7"));

        assertThat(check()).startsWith("1 ").contains("the .debs are", "nothing is published");
    }

    @Test
    void aMissingArm64RpmIsRefused() throws Exception {
        Files.delete(rpmPath("arm64", TRANSPORT, "aarch64", "1.2.3-snapshot.7"));

        assertThat(check()).startsWith("1 ").contains("the .rpms are", "nothing is published");
    }

    @Test
    void anotherRunsVersionIsRefused() throws Exception {
        Files.delete(rpmPath("arm64", TRANSPORT, "aarch64", "1.2.3-snapshot.7"));
        rpm("arm64", TRANSPORT, "aarch64", "1.2.3-snapshot.6");

        assertThat(check()).startsWith("1 ").contains("several versions", "nothing is published");
    }

    private Path debPath(
            final String job, final String name, final String arch, final String version) {
        return dir.resolve("packages")
                .resolve(job)
                .resolve(name + "_" + version + "_" + arch + ".deb");
    }

    private void deb(final String job, final String name, final String arch, final String version)
            throws IOException {
        final Path deb = debPath(job, name, arch, version);
        Files.createDirectories(deb.getParent());
        Files.writeString(
                deb,
                "Package: " + name + "\nArchitecture: " + arch + "\nVersion: " + version + "\n");
    }

    private Path rpmPath(
            final String job, final String name, final String arch, final String version) {
        return dir.resolve("packages")
                .resolve(job)
                .resolve(Path.of("rpm", name, "RPMS", arch))
                .resolve(name + "-" + version + "." + arch + ".rpm");
    }

    private void rpm(final String job, final String name, final String arch, final String version)
            throws IOException {
        final Path rpm = rpmPath(job, name, arch, version);
        Files.createDirectories(rpm.getParent());
        Files.writeString(rpm, "");
    }

    /** The script's exit code and what it says. */
    private String check() throws Exception {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        final Path dpkg = bin.resolve("dpkg-deb");
        Files.writeString(dpkg, DPKG_DEB);
        Files.setPosixFilePermissions(dpkg, PosixFilePermissions.fromString("rwx------"));
        final ProcessBuilder builder =
                new ProcessBuilder(
                                "bash",
                                ".github/scripts/packages-complete.sh",
                                dir.resolve("packages").toString())
                        .redirectErrorStream(true);
        builder.environment().merge("PATH", bin.toString(), (path, own) -> own + ":" + path);
        final Process process = builder.start();
        final String said =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("the script ends").isTrue();
        return process.exitValue() + " " + said;
    }
}
