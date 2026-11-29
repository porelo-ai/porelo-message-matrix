package org.fuin.porelo.message.matrix;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

/**
 * Deactivates a person's accounts as the homeserver's administrator and keeps their login taken on
 * this host: recorded first, so the gate refuses new accounts while the existing ones are taken
 * out.
 */
final class ExpelService {

    private static final int ROUNDS = 5;

    /** The login to expel, by the administrator whose token Porelo holds. */
    record Request(String login, String adminToken) {

        /** Names the login, never the token. */
        @Override
        public String toString() {
            return "Request[login=" + login + "]";
        }
    }

    /**
     * The login, whether this host knew it - by a record or by accounts - and the accounts
     * deactivated, the provisioning account first.
     */
    record Answer(String login, boolean known, List<String> expelled) {

        Answer {
            expelled = List.copyOf(expelled);
        }
    }

    private final MatrixClient nobody;

    private final Administrator.Retake retake;

    private final Path home;

    /**
     * On the homeserver {@code nobody} reaches, its administrator taken back by {@code retake}
     * where it was just restored; {@code home} is the homeserver's directory, which holds the
     * logins expelled.
     */
    ExpelService(final MatrixClient nobody, final Administrator.Retake retake, final Path home) {
        this.nobody = nobody;
        this.retake = retake;
        this.home = home;
    }

    Answer expel(final Request request) throws Failure {
        final Accounts.Session admin =
                Administrator.session(nobody, request.adminToken(), "", retake);
        final AdminRoom room = AdminRoom.of(nobody.as(request.adminToken()), admin.userId());
        return expel(request.login(), AdminRoom.server(admin.userId()), room);
    }

    /** Record first, so the gate refuses new accounts while the existing ones are taken out. */
    Answer expel(final String login, final String server, final AdminRoom room) throws Failure {
        Login.name(login);
        List<String> left = accounts(login, server, room.users());
        final boolean known = record(login, !left.isEmpty());
        final List<String> done = new ArrayList<>();
        final int rounds = Limits.tries(ROUNDS);
        for (int round = 0; !left.isEmpty(); round++) {
            if (round == rounds) {
                throw new Failure(
                        Exit.TEMPORARY,
                        "accounts of "
                                + login
                                + " are still listed after "
                                + rounds
                                + " rounds: "
                                + String.join(", ", left));
            }
            for (final String id : left) {
                room.deactivate(id);
                if (!done.contains(id)) {
                    done.add(id);
                }
            }
            left = accounts(login, server, room.users());
        }
        return new Answer(login, known, done);
    }

    static List<String> accounts(final String login, final String server, final List<String> ids) {
        final List<String> found = new ArrayList<>();
        final String provisioning = "@porelo." + login + ":" + server;
        for (final String id : ids) {
            if (!Login.owns(login, id, server)) {
                continue;
            }
            if (id.equals(provisioning)) {
                found.addFirst(id);
            } else {
                found.add(id);
            }
        }
        return found;
    }

    /** Unknown logins stay available; a previous record makes a repeated expel known. */
    boolean record(final String login, final boolean listed) throws Failure {
        final Path dir = home.resolve(Expel.DIRECTORY);
        final Path record = dir.resolve(Login.name(login));
        if (Files.exists(record)) {
            return true;
        }
        if (!listed) {
            return false;
        }
        try {
            Files.createDirectories(
                    dir,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
            // A directory made earlier, or by hand, is narrowed too.
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
            try {
                Files.createFile(
                        record,
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
            } catch (final FileAlreadyExistsException ex) {
                // Another expel recorded the same login first.
            }
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "cannot record " + login + " as expelled in " + dir + ": " + ex.getMessage(),
                    ex);
        }
        return true;
    }
}
