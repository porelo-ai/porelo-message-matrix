package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Set;

/**
 * What the local homeserver's unit needs before every start: its backups directory, the
 * registration token made once, the gate's socket directory, and its environment file - empty, or
 * in gate mode the homeserver's private Unix socket. The token is a file readable by this account
 * alone: the homeserver reads it to let accounts register, and Porelo reads it to register the
 * accounts of its tasks, so it exists in one place.
 */
final class HomeserverTokenService {

    /**
     * Where the account keeps what the unit mounts, each found only when first needed, so a place
     * that cannot be found fails where it always failed.
     */
    interface Places {

        /** Where the unit has the homeserver write its backups. */
        Path backups() throws Failure;

        /** The registration token's file, alone in the directory the unit mounts for it. */
        Path token() throws Failure;

        /** The homeserver's configuration directory. */
        Path home() throws Failure;

        /** Whether the homeserver's configuration puts it behind the gate. */
        boolean gated() throws IOException, Failure;

        /** Whether the account names a runtime directory at all. */
        boolean namesRuntime();

        /** The gate's directory in the account's runtime directory. */
        Path runtime() throws Failure;
    }

    private static final Set<PosixFilePermission> OWNER_ONLY =
            PosixFilePermissions.fromString("rw-------");

    private static final Set<PosixFilePermission> OWNER_ONLY_DIR =
            PosixFilePermissions.fromString("rwx------");

    private static final int BYTES = 32;

    private final Places places;

    HomeserverTokenService(final Places places) {
        this.places = places;
    }

    /** Everything the unit mounts, made or checked, in the order a start needs it. */
    void prepare() throws Failure {
        backups();
        token();
        gateDirectory();
        tlsEnv();
    }

    /**
     * The environment file the unit hands podman, written before every start so no earlier listener
     * setting stays in it: empty, or in gate mode the homeserver's private Unix socket.
     */
    private void tlsEnv() throws Failure {
        final Path file = places.home().resolve(HomeserverToken.TLS_ENV);
        try {
            ownDirectory(file);
            final Path draft =
                    Files.createTempFile(
                            file.getParent(),
                            ".tls-env-",
                            ".draft",
                            PosixFilePermissions.asFileAttribute(OWNER_ONLY));
            try {
                Files.writeString(
                        draft,
                        places.gated()
                                ? "TUWUNEL_UNIX_SOCKET_PATH=/gate/homeserver.sock\n"
                                        + "TUWUNEL_UNIX_SOCKET_PERMS=600\n"
                                : "",
                        StandardCharsets.US_ASCII);
                Files.move(draft, file, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(draft);
            }
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot write the homeserver's environment file "
                            + file
                            + ": "
                            + ex.getMessage(),
                    ex);
        }
    }

    private void token() throws Failure {
        final Path file = places.token();
        try {
            moveIntoItsDirectory(file);
            ownDirectory(file);
            if (Files.exists(file)) {
                // An existing token is kept: Porelo may hold it, and a new one would lock Porelo
                // out without a word. An empty file is none - a start stopped before writing it -
                // and Porelo can hold nothing of it, so it is made anew.
                if (!Files.getPosixFilePermissions(file).equals(OWNER_ONLY)) {
                    throw new Failure(
                            Exit.CONFIG,
                            file + " is readable by more than its owner; fix it or remove it");
                }
                if (Files.size(file) > 0) {
                    return;
                }
                Files.delete(file);
            }
            final byte[] random = new byte[BYTES];
            new SecureRandom().nextBytes(random);
            final String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            // Written whole beside it with its final permissions, never readable by others, then
            // linked in under its name: a link never replaces a token another start made first, and
            // the name never stands for a file half written.
            final Path draft =
                    Files.createTempFile(
                            file.getParent(),
                            ".registration-token-",
                            ".draft",
                            PosixFilePermissions.asFileAttribute(OWNER_ONLY));
            try {
                Files.writeString(draft, token, StandardCharsets.US_ASCII);
                Files.createLink(file, draft);
            } finally {
                Files.deleteIfExists(draft);
            }
        } catch (final FileAlreadyExistsException ex) {
            // Another start made it between the check and the link: that one is the token.
            return;
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot make the registration token " + file + ": " + ex.getMessage(),
                    ex);
        }
    }

    /** The unit mounts this directory even when its homeserver serves only TCP. */
    private void gateDirectory() throws Failure {
        try {
            if (places.namesRuntime() || places.gated()) {
                GateFiles.privateDirectory(places.runtime());
            }
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG, "cannot prepare the homeserver's private socket directory", ex);
        }
    }

    /**
     * The directory the unit mounts for the homeserver's backups, which must exist before it does:
     * the account's alone, since a backup holds every token and password hash.
     */
    private void backups() throws Failure {
        final Path dir = places.backups();
        try {
            if (!Files.isDirectory(dir)) {
                Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(OWNER_ONLY_DIR));
            }
            Files.setPosixFilePermissions(dir, OWNER_ONLY_DIR);
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot make the homeserver's backup directory " + dir + ": " + ex.getMessage(),
                    ex);
        }
    }

    /**
     * A token an earlier version kept beside the configuration moved into its own directory, once.
     * The unit mounts that directory so nothing else of the account's configuration directory is
     * visible inside the container.
     */
    private void moveIntoItsDirectory(final Path file) throws IOException, Failure {
        final Path earlier = places.home().resolve(HomeserverToken.NAME);
        if (!Files.isRegularFile(earlier)) {
            return;
        }
        if (Files.exists(file) && Files.size(file) > 0) {
            // In place already, from a start stopped before it removed the earlier name.
            Files.deleteIfExists(earlier);
            return;
        }
        // An empty one is none, left by a start stopped before writing it.
        Files.deleteIfExists(file);
        ownDirectory(file);
        // Linked in, then the earlier name removed: a link never replaces a token another start put
        // there first, and two starts at once both end with the one token.
        try {
            Files.createLink(file, earlier);
        } catch (final FileAlreadyExistsException | NoSuchFileException ex) {
            // Another start moved it between the check and the link.
        }
        Files.deleteIfExists(earlier);
    }

    /** The token's directory, made if missing, and entered by its owner alone either way. */
    private static void ownDirectory(final Path file) throws IOException {
        final Path dir = file.getParent();
        if (dir == null) {
            return;
        }
        if (!Files.isDirectory(dir)) {
            Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(OWNER_ONLY_DIR));
        }
        Files.setPosixFilePermissions(dir, OWNER_ONLY_DIR);
    }
}
