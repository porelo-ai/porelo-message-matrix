package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * What the packages declare, read from the packages the build made. A machine's setup offers a
 * package by what it provides, so a package that provides the wrong thing is one a new person
 * cannot choose.
 */
class PackagesIT {

    private static final Path TARGET = Path.of("target");

    /** The newest package whose file name starts so - the build may leave older ones beside it. */
    private static Path newest(final Path dir, final String prefix, final String suffix)
            throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(
                            f ->
                                    f.getFileName().toString().startsWith(prefix)
                                            && f.toString().endsWith(suffix))
                    .max(Comparator.comparing(f -> f.toFile().lastModified()))
                    .orElseThrow(
                            () ->
                                    new IllegalStateException(
                                            "no " + prefix + "*" + suffix + " under " + dir));
        }
    }

    private static String run(final String... command) throws IOException, InterruptedException {
        final Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as("%s: %s", List.of(command), output).isZero();
        return output;
    }

    @Test
    @DisplayName(
            "The .debs provide what setup offers them by, and the transport brings the filter, never the homeserver")
    void debsProvide() throws Exception {
        assumeTrue(Transport.isNative(), "only a native build makes the packages");
        final Path transport = newest(TARGET, "porelo-message-transport-matrix_", ".deb");
        final Path homeserver = newest(TARGET, "porelo-matrix-homeserver_", ".deb");

        assertThat(run("dpkg-deb", "-f", transport.toString(), "Provides").strip())
                .isEqualTo("porelo-transport");
        assertThat(run("dpkg-deb", "-f", homeserver.toString(), "Provides").strip())
                .isEqualTo("porelo-homeserver");
        // Chosen, never pulled in: a machine that talks only on its gate's homeserver needs no
        // local one.
        assertThat(run("dpkg-deb", "-f", transport.toString(), "Depends", "Recommends"))
                .doesNotContain("porelo-matrix-homeserver");
        // Porelo sends nothing without the filter: whoever installs a transport gets it, however
        // they install.
        assertThat(run("dpkg-deb", "-f", transport.toString(), "Depends"))
                .contains("porelo-message-sluice-filter");
    }

    @Test
    @DisplayName("The .rpms provide the same")
    void rpmsProvide() throws Exception {
        assumeTrue(Transport.isNative(), "only a native build makes the packages");
        final Path rpms = TARGET.resolve("rpm");
        final Path transport = newest(rpms, "porelo-message-transport-matrix-", ".rpm");
        final Path homeserver = newest(rpms, "porelo-matrix-homeserver-", ".rpm");

        assertThat(run("rpm", "-qp", "--provides", transport.toString()))
                .contains("porelo-transport");
        assertThat(run("rpm", "-qp", "--provides", homeserver.toString()))
                .contains("porelo-homeserver");
        assertThat(run("rpm", "-qp", "--requires", transport.toString()))
                .doesNotContain("porelo-matrix-homeserver")
                .contains("porelo-message-sluice-filter");
    }

    @Test
    @DisplayName(
            "Both transport packages name this machine's architecture, the homeserver's name none")
    void packagesNameTheirArchitecture() throws Exception {
        assumeTrue(Transport.isNative(), "only a native build makes the packages");
        final boolean arm = System.getProperty("os.arch").equals("aarch64");
        final Path rpms = TARGET.resolve("rpm");

        assertThat(debArchitecture("porelo-message-transport-matrix_"))
                .isEqualTo(arm ? "arm64" : "amd64");
        assertThat(rpmArchitecture(rpms, "porelo-message-transport-matrix-"))
                .isEqualTo(arm ? "aarch64" : "x86_64");
        assertThat(debArchitecture("porelo-matrix-homeserver_")).isEqualTo("all");
        assertThat(rpmArchitecture(rpms, "porelo-matrix-homeserver-")).isEqualTo("noarch");
    }

    /**
     * A .deb's architecture, which its file's name must carry too: it is stored under that name.
     */
    private static String debArchitecture(final String prefix) throws Exception {
        final Path deb = newest(TARGET, prefix, ".deb");
        final String arch = run("dpkg-deb", "-f", deb.toString(), "Architecture").strip();
        assertThat(deb.getFileName().toString()).endsWith("_" + arch + ".deb");
        return arch;
    }

    private static String rpmArchitecture(final Path rpms, final String prefix) throws Exception {
        final Path rpm = newest(rpms, prefix, ".rpm");
        final String said = run("rpm", "-qp", "--queryformat", "\n%{ARCH}", rpm.toString());
        return said.substring(said.lastIndexOf('\n') + 1).strip();
    }

    @Test
    @DisplayName(
            "Every package built carries the project's version as the packaging maps it, read from the package")
    void packagesCarryTheProjectsVersion() throws Exception {
        assumeTrue(Transport.isNative(), "only a native build makes the packages");
        final String project =
                javax.xml.xpath.XPathFactory.newInstance()
                        .newXPath()
                        .evaluate(
                                "/project/version",
                                javax.xml.parsers.DocumentBuilderFactory.newInstance()
                                        .newDocumentBuilder()
                                        .parse(Path.of("pom.xml").toFile()));
        final boolean snapshot = project.endsWith("-SNAPSHOT");
        final String version = project.replaceFirst("-SNAPSHOT$", "");
        // Worked out here from the raw parts, never read back from deb.version or rpm.release, so a
        // mistake in
        // the pom's mapping is not the answer it is held to.
        final String run = System.getProperty("porelo.snapshot.run");
        final String suffix = System.getProperty("porelo.snapshot.suffix", "");
        assertThat(run).as("the run number the build passes to its integration tests").isNotNull();
        final String deb = snapshot ? version + "~snapshot." + run + suffix : version;
        final String rpm = version + " " + (snapshot ? "snapshot." + run : "1");
        final Path rpms = TARGET.resolve("rpm");

        // A plugin may take its version from a property the parent sets for something else; only
        // the built
        // package shows which one it took.
        for (final String name :
                List.of("porelo-message-transport-matrix_", "porelo-matrix-homeserver_")) {
            assertThat(
                            run(
                                            "dpkg-deb",
                                            "-f",
                                            newest(TARGET, name, ".deb").toString(),
                                            "Version")
                                    .strip())
                    .as("the version of %s*.deb", name)
                    .isEqualTo(deb);
        }
        for (final String name :
                List.of("porelo-message-transport-matrix-", "porelo-matrix-homeserver-")) {
            // rpm may warn on its own lines first, about a database a query of a package file does
            // not need.
            final String said =
                    run(
                            "rpm",
                            "-qp",
                            "--queryformat",
                            "\n%{VERSION} %{RELEASE}",
                            newest(rpms, name, ".rpm").toString());
            assertThat(said.substring(said.lastIndexOf('\n') + 1).strip())
                    .as("the version and release of %s*.rpm", name)
                    .isEqualTo(rpm);
        }
    }

    @Test
    @DisplayName(
            "Both packages name the newest glibc and zlib the executable needs, measured from it with objdump -T")
    void floorsMatchTheExecutable() throws Exception {
        assumeTrue(Transport.isNative(), "only a native build makes the packages");
        final String symbols =
                run("objdump", "-T", TARGET.resolve("porelo-message-transport-matrix").toString());
        final String glibc = newestVersion(symbols, "GLIBC_");
        final String zlib = newestVersion(symbols, "ZLIB_");
        final Path deb = newest(TARGET, "porelo-message-transport-matrix_", ".deb");
        final Path rpm = newest(TARGET.resolve("rpm"), "porelo-message-transport-matrix-", ".rpm");

        assertThat(run("dpkg-deb", "-f", deb.toString(), "Depends"))
                .contains("libc6 (>= " + glibc + ")", "zlib1g (>= 1:" + zlib + ")");
        assertThat(run("rpm", "-qp", "--requires", rpm.toString()))
                .contains(
                        "libc.so.6(GLIBC_" + glibc + ")(64bit)",
                        "libz.so.1(ZLIB_" + zlib + ")(64bit)");
    }

    @Test
    @DisplayName(
            "Both transport packages ship the licenses of what is compiled into the executable,"
                    + " and the .deb's copyright names them")
    void packagesShipTheThirdPartyNotices() throws Exception {
        assumeTrue(Transport.isNative(), "only a native build makes the packages");
        final Path deb = newest(TARGET, "porelo-message-transport-matrix_", ".deb");
        final Path rpm = newest(TARGET.resolve("rpm"), "porelo-message-transport-matrix-", ".rpm");
        final Path built = TARGET.resolve("THIRD-PARTY-NOTICES");
        final String notices = Files.readString(built);

        // A section for every runtime jar and for the runtime the image is built with, and the
        // notice of the parser jackson-core embeds, which only the jar itself carries.
        assertThat(notices)
                .containsPattern("(?m)^com\\.fasterxml\\.jackson\\.core:jackson-annotations:")
                .containsPattern("(?m)^com\\.fasterxml\\.jackson\\.core:jackson-core:")
                .containsPattern("(?m)^com\\.fasterxml\\.jackson\\.core:jackson-databind:")
                .containsPattern("(?m)^org\\.jspecify:jspecify:")
                .containsPattern("(?m)^org\\.fuin\\.porelo:porelo-contracts-base:")
                .containsPattern("(?m)^org\\.fuin\\.porelo:porelo-contracts-messaging:")
                .containsPattern("(?m)^org\\.fuin\\.porelo:porelo-forge-http:")
                .containsPattern("(?m)^org\\.fuin\\.porelo:porelo-telemetry:")
                .containsPattern("(?m)^io\\.opentelemetry:opentelemetry-sdk:")
                .containsPattern("(?m)^io\\.opentelemetry:opentelemetry-exporter-otlp:")
                .containsPattern("(?m)^GraalVM runtime ")
                .contains("Werner Randelshofer");

        final String doc = "./usr/share/doc/porelo-message-transport-matrix/";
        assertThat(run("dpkg-deb", "-c", deb.toString()))
                .contains(doc + "THIRD-PARTY-NOTICES", doc + "copyright");
        assertThat(extract(deb, doc + "copyright"))
                .contains("/usr/share/doc/porelo-message-transport-matrix/THIRD-PARTY-NOTICES");
        assertThat(extract(deb, doc + "THIRD-PARTY-NOTICES")).isEqualTo(notices);

        assertThat(run("rpm", "-qpl", rpm.toString()))
                .contains(
                        "/usr/share/licenses/porelo-message-transport-matrix/THIRD-PARTY-NOTICES");
    }

    @Test
    @DisplayName(
            "Both packages install the transport where Porelo finds the adapter matrix, and the"
                    + " homeserver's unit runs it from there")
    void packagesInstallTheAdapterWherePoreloFindsIt() throws Exception {
        assumeTrue(Transport.isNative(), "only a native build makes the packages");
        final String adapter = "/usr/libexec/porelo/adapters/matrix/adapter";
        final Path deb = newest(TARGET, "porelo-message-transport-matrix_", ".deb");
        final Path rpm = newest(TARGET.resolve("rpm"), "porelo-message-transport-matrix-", ".rpm");
        final Path unitDeb = newest(TARGET, "porelo-matrix-homeserver_", ".deb");

        final String debFiles = run("dpkg-deb", "-c", deb.toString());
        assertThat(debFiles)
                .as("the .deb installs the executable as %s", adapter)
                .containsPattern("(?m)^-rwxr-xr-x root/root .* \\." + adapter + "$")
                .as("Porelo reads the old place no more")
                .doesNotContain("/usr/libexec/porelo/transports");
        final String rpmFiles =
                run(
                        "rpm",
                        "-qp",
                        "--queryformat",
                        "[%{FILEMODES:perms} %{FILENAMES}\n]",
                        rpm.toString());
        assertThat(rpmFiles)
                .as("the .rpm installs the executable as %s", adapter)
                .containsPattern("(?m)^-rwxr-xr-x " + adapter + "$")
                .doesNotContain("/usr/libexec/porelo/transports");

        final String unit =
                extract(unitDeb, "./usr/lib/systemd/user/porelo-matrix-homeserver.service");
        assertThat(unit)
                .as("a unit naming a path no package installs would never start the homeserver")
                .containsPattern("(?m)^ExecStartPre=" + adapter + " homeserver-token$");
    }

    @Test
    @DisplayName(
            "Both transport packages ship the person's client socket pair as system templates that"
                    + " name no port and carry each connection to the gate as the person")
    void packagesShipTheClientSocketPair() throws Exception {
        assumeTrue(Transport.isNative(), "only a native build makes the packages");
        final String dir = "/usr/lib/systemd/system/";
        final String socket = dir + "porelo-matrix-client@.socket";
        final String service = dir + "porelo-matrix-client@.service";
        final Path deb = newest(TARGET, "porelo-message-transport-matrix_", ".deb");
        final Path rpm = newest(TARGET.resolve("rpm"), "porelo-message-transport-matrix-", ".rpm");

        final String debFiles = run("dpkg-deb", "-c", deb.toString());
        final String rpmFiles =
                run(
                        "rpm",
                        "-qp",
                        "--queryformat",
                        "[%{FILEMODES:perms} %{FILEUSERNAME}/%{FILEGROUPNAME} %{FILENAMES}"
                                + " %{FILEDIGESTS}\n]",
                        rpm.toString());
        for (final String unit : List.of(socket, service)) {
            assertThat(debFiles)
                    .as("the .deb installs %s root-owned and writable by root alone", unit)
                    .containsPattern("(?m)^-rw-r--r-- root/root .* \\." + unit + "$");
            // The same file in both: a digest of what the .deb holds, so the .rpm cannot map
            // another.
            assertThat(rpmFiles)
                    .as("the .rpm installs %s as the .deb does, byte for byte", unit)
                    .containsPattern(
                            "(?m)^-rw-r--r-- root/root "
                                    + java.util.regex.Pattern.quote(unit)
                                    + " "
                                    + sha256(extract(deb, "." + unit))
                                    + "$");
        }

        final String socketText = extract(deb, "." + socket);
        // A default port would listen for a person before their installation picked one, and
        // another account could already hold it.
        assertThat(socketText)
                .as("the shipped socket names no listen address; the installation's drop-in does")
                .doesNotContainPattern("(?m)^\\s*Listen")
                .as("one proxy for the person, never a process per connection")
                .containsPattern("(?m)^Accept=no$")
                .containsPattern("(?m)^WantedBy=sockets\\.target$");
        final String serviceText = extract(deb, "." + service);
        // Run as the instance's login, the proxy is the person to the gate's SO_PEERCRED; run as
        // root, every caller of the port would be root to it.
        assertThat(serviceText)
                .as("the proxy runs as the person the instance names, against the gate's socket")
                .containsPattern("(?m)^User=%i$")
                .containsPattern(
                        "(?m)^ExecStart=/usr/lib/systemd/systemd-socket-proxyd (--exit-idle-time=\\S+ )?"
                                + java.util.regex.Pattern.quote(Describe.CLIENT_SOCKET)
                                + "$")
                .doesNotContainPattern("(?m)^\\[Install\\]");
    }

    @Test
    @DisplayName(
            "The homeserver packages ship the holder's unit, which the homeserver's unit pulls in and"
                    + " which skips an account's own homeserver")
    void homeserverPackagesShipTheHolder() throws Exception {
        assumeTrue(Transport.isNative(), "only a native build makes the packages");
        final String hold = "/usr/lib/systemd/user/porelo-matrix-hold.service";
        final Path deb = newest(TARGET, "porelo-matrix-homeserver_", ".deb");
        final Path rpm = newest(TARGET.resolve("rpm"), "porelo-matrix-homeserver-", ".rpm");

        assertThat(run("dpkg-deb", "-c", deb.toString()))
                .containsPattern("(?m)^-rw-r--r-- root/root .* \\." + hold + "$");
        assertThat(
                        run(
                                "rpm",
                                "-qp",
                                "--queryformat",
                                "[%{FILEMODES:perms} %{FILENAMES}\n]",
                                rpm.toString()))
                .containsPattern("(?m)^-rw-r--r-- " + hold + "$");
        // Without the pull, no holder runs and a removal takes the homeserver with its rooms.
        assertThat(extract(deb, "./usr/lib/systemd/user/porelo-matrix-homeserver.service"))
                .containsPattern("(?m)^Wants=.*\\bporelo-matrix-hold\\.service\\b");
        // Without the condition, every account's own homeserver would hold the installation's
        // feature.
        assertThat(extract(deb, "." + hold))
                .containsPattern(
                        "(?m)^ExecCondition=/usr/libexec/porelo/adapters/matrix/adapter hold --gate-only$")
                .containsPattern("(?m)^ExecStart=/usr/libexec/porelo/adapters/matrix/adapter hold$")
                .doesNotContainPattern("(?m)^BindsTo=");
    }

    /** The hex SHA-256 of a text, as rpm lists a file's digest. */
    private static String sha256(final String text) throws Exception {
        return java.util.HexFormat.of()
                .formatHex(
                        java.security.MessageDigest.getInstance("SHA-256")
                                .digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /** One file's text out of a .deb, by its path in the data archive. */
    private static String extract(final Path deb, final String member)
            throws IOException, InterruptedException {
        final Path dir = Files.createTempDirectory(TARGET, "deb-");
        run("dpkg-deb", "-x", deb.toString(), dir.toString());
        return Files.readString(dir.resolve(member));
    }

    /** The highest version of a symbol prefix in objdump's output, compared number by number. */
    private static String newestVersion(final String symbols, final String prefix) {
        final java.util.regex.Matcher m =
                java.util.regex.Pattern.compile(prefix + "([0-9]+(?:\\.[0-9]+)*)").matcher(symbols);
        String newest = null;
        while (m.find()) {
            if (newest == null || compare(m.group(1), newest) > 0) {
                newest = m.group(1);
            }
        }
        assertThat(newest).as("the executable needs some %s symbol", prefix).isNotNull();
        return newest;
    }

    private static int compare(final String a, final String b) {
        final String[] x = a.split("\\.");
        final String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            final int d =
                    Integer.compare(
                            i < x.length ? Integer.parseInt(x[i]) : 0,
                            i < y.length ? Integer.parseInt(y[i]) : 0);
            if (d != 0) {
                return d;
            }
        }
        return 0;
    }
}
