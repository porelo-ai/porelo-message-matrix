package org.fuin.porelo.message.matrix;

import static org.fuin.porelo.message.matrix.HomeserverConf.configHome;
import static org.fuin.porelo.message.matrix.HomeserverConf.directory;
import static org.fuin.porelo.message.matrix.LocalHomeserver.CONTAINER;
import static org.fuin.porelo.message.matrix.LocalHomeserver.UNIT;
import static org.fuin.porelo.message.matrix.LocalHomeserver.VOLUME;
import static org.fuin.porelo.message.matrix.LocalHomeserver.cidFile;
import static org.fuin.porelo.message.matrix.LocalHomeserver.systemctl;
import static org.fuin.porelo.message.matrix.LocalHomeserver.systemctlChange;
import static org.fuin.porelo.message.matrix.LocalHomeserver.systemctlRead;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Removes the account's homeserver resources and transport state. */
final class HomeserverClear {

    private HomeserverClear() {}

    /**
     * Everything the transport left on this account, once no project uses it any more: the
     * homeserver stopped and disabled, its container and database removed, its port and
     * registration token, and every poll position. The package stays; clearing is not uninstalling.
     * Run again, it finds nothing and says so.
     */
    static ClearReport clear(final Map<String, String> env) throws Failure {
        // Before anything is asked or deleted: without the account's session nothing is touched.
        final UserSession session = UserSession.of(env);
        final ClearReport report = new ClearReport();
        final List<String> withheld = UserSession.withheld(env, List.of());
        final boolean installed =
                systemctlRead(session, withheld, "show", UNIT, "-p", "LoadState", "--value")
                        .strip()
                        .equals("loaded");
        if (installed) {
            final boolean enabled = systemctl(session, "is-enabled", "-q", UNIT).isPresent();
            final boolean active = systemctl(session, "is-active", "-q", UNIT).isPresent();
            if (enabled || active) {
                final Ran disabled = systemctlChange(session, withheld, "disable", "--now", UNIT);
                if (disabled.ok()) {
                    report.removed("the homeserver: " + UNIT + " stopped and disabled");
                } else {
                    report.kept(
                            "the homeserver " + UNIT,
                            "systemctl --user disable --now "
                                    + UNIT
                                    + " failed, "
                                    + disabled.failure());
                }
            }
        }
        // Only the unit's own container, by the id podman gave it: one somebody else named so
        // is not ours.
        // The unit's stop removes it already; this catches one a crash left behind.
        final @Nullable Path cid = cidFile(env);
        if (cid != null && Files.isRegularFile(cid)) {
            final Ran removed =
                    podman(session, withheld, "rm", "-f", "-v", "-i", "--cidfile=" + cid);
            if (removed.ok()) {
                report.removed("the container " + CONTAINER);
            } else {
                report.kept("the container " + CONTAINER, "podman rm failed, " + removed.failure());
            }
        }
        if (podman(session, withheld, "volume", "exists", VOLUME).ok()) {
            final Ran removed = podman(session, withheld, "volume", "rm", "-f", VOLUME);
            if (removed.ok()) {
                report.removed("the homeserver's database, the podman volume " + VOLUME);
            } else {
                report.kept(
                        "the podman volume " + VOLUME,
                        "podman volume rm failed, " + removed.failure());
            }
        }
        final Path backups = Keep.backups(env);
        if (Files.isDirectory(backups)) {
            try (var walk = Files.walk(backups)) {
                for (final Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
                report.removed("the homeserver's backups, " + backups);
            } catch (final IOException ex) {
                report.kept(backups.toString(), ex.getMessage());
            }
        }
        final Path conf = directory(env).resolve("homeserver.conf");
        delete(conf, report, "the homeserver's port, " + conf);
        final Path token = HomeserverToken.file(env);
        delete(token, report, "the homeserver's registration token, " + token);
        final Path earlier = directory(env).resolve("registration-token");
        if (Files.exists(earlier)) {
            delete(earlier, report, "the homeserver's registration token, " + earlier);
        }
        final Path tlsEnv = directory(env).resolve(HomeserverToken.TLS_ENV);
        delete(tlsEnv, report, "the homeserver's " + HomeserverToken.TLS_ENV + ", " + tlsEnv);
        // The expelled logins and the gate's administrator go with the accounts they name; the
        // gate's socket directory with the homeserver; and what an earlier version made to publish
        // the homeserver, which nothing serves any more: its CA and keys, its machines' tokens and
        // records, and the published address's drop-in.
        final List<Path> records =
                new ArrayList<>(
                        List.of(
                                directory(env).resolve(Expel.DIRECTORY),
                                GateFiles.directory(env),
                                directory(env).resolve("ca.crt"),
                                directory(env).resolve("ca.key"),
                                directory(env).resolve("tls"),
                                directory(env).resolve(".certificate.lock"),
                                directory(env).resolve(".tokens.lock"),
                                directory(env).resolve("machine-tokens"),
                                directory(env).resolve("expelled-machines"),
                                directory(env).resolve("known-machines"),
                                configHome(env)
                                        .resolve(
                                                "systemd/user/porelo-matrix-homeserver-vpn.socket.d")));
        if (env.get("XDG_RUNTIME_DIR") != null) {
            records.add(GateFiles.runtime(env));
        }
        for (final Path dir : records) {
            if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
                try (var walk = Files.walk(dir)) {
                    for (final Path path :
                            walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                    report.removed("the homeserver's records in " + dir);
                } catch (final IOException ex) {
                    report.kept(dir.toString(), ex.getMessage());
                }
            }
        }
        for (final Path dir : List.of(HomeserverToken.directory(env), directory(env))) {
            try {
                Files.deleteIfExists(dir);
            } catch (final IOException ex) {
                // Something else is in it, which is not the transport's to remove.
            }
        }
        final Path state = StateDirectory.of(env);
        if (Files.isDirectory(state)) {
            try (var walk = Files.walk(state)) {
                for (final Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
                report.removed("every poll and room position and reference, " + state);
            } catch (final IOException ex) {
                report.kept(state.toString(), ex.getMessage());
            }
        }
        return report;
    }

    static void delete(final Path file, final ClearReport report, final String what) {
        try {
            if (Files.deleteIfExists(file)) {
                report.removed(what);
            }
        } catch (final IOException ex) {
            report.kept(what, ex.getMessage());
        }
    }

    /** Runs podman with nothing beside the session's environment. */
    private static Ran podman(
            final UserSession session, final List<String> withheld, final String... args)
            throws Failure {
        return LocalHomeserver.podman(session, List.of(args), Map.of(), withheld);
    }
}
