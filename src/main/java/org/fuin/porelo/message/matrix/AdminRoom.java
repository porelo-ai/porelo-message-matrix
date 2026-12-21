package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The homeserver's admin room, where its administrator - the first account registered - gives
 * commands and the server answers. Tuwunel offers no HTTP call for listing or removing accounts;
 * this is how it is done.
 */
final class AdminRoom {

    private static final Duration ANSWER_TIMEOUT = Duration.ofSeconds(20);

    private static final Duration CHECK_INTERVAL = Duration.ofMillis(250);

    /**
     * What a command's argument may be: a user or room id, or a password made here - one word of
     * visible characters. A command is a line of text; an argument with a space or a line break in
     * it, read from a room's members say, would be a second command.
     */
    private static final Pattern ARGUMENT = Pattern.compile("[!@A-Za-z0-9][\\x21-\\x7e]{0,254}");

    /** The answer to {@code list-users}: how many, then one id a line in a code block. */
    private static final Pattern FOUND =
            Pattern.compile(
                    "Found ([0-9]{1,9}) local user account\\(s\\):\n```\n((?:[^\n]*\n)*)```\\s*");

    private final MatrixClient admin;

    private final String adminId;

    private final String room;

    private AdminRoom(final MatrixClient admin, final String adminId, final String room) {
        this.admin = admin;
        this.adminId = adminId;
        this.room = room;
    }

    /** The admin room the account is in - which it is only if it is the administrator. */
    static AdminRoom of(final MatrixClient admin, final String adminId) throws Failure {
        final String alias = "#admins:" + server(adminId);
        for (final JsonNode joined :
                admin.get("/_matrix/client/v3/joined_rooms").path("joined_rooms")) {
            final JsonNode name =
                    admin.find(
                            "/_matrix/client/v3/rooms/"
                                    + MatrixClient.segment(joined.asText())
                                    + "/state/m.room.canonical_alias");
            if (name != null && alias.equals(name.path("alias").asText())) {
                return new AdminRoom(admin, adminId, joined.asText());
            }
        }
        throw new Failure(
                Exit.CONFIG,
                adminId + " is not in " + alias + ": it is not this homeserver's administrator");
    }

    static String server(final String userId) {
        return userId.substring(userId.indexOf(':') + 1);
    }

    /** A command given and the server's reply to it, each by its event. */
    record Reply(String sent, String answer, String body) {

        /** Names the events only: the body may quote a password a command set. */
        @Override
        public String toString() {
            return "Reply[sent=" + sent + ", answer=" + answer + "]";
        }
    }

    /** Gives the command and answers the server's reply to it. */
    String command(final String text) throws Failure {
        return reply(text).body();
    }

    private Reply reply(final String text) throws Failure {
        final String txn = "porelo-admin-" + Accounts.password();
        final String sent =
                admin.put(
                                "/_matrix/client/v3/rooms/"
                                        + MatrixClient.segment(room)
                                        + "/send/m.room.message/"
                                        + txn,
                                MatrixClient.JSON
                                        .createObjectNode()
                                        .put("msgtype", "m.text")
                                        .put("body", text))
                        .path("event_id")
                        .asText("");
        final Duration answerTimeout = Limits.services(ANSWER_TIMEOUT);
        final Instant deadline = Instant.now().plus(answerTimeout);
        while (Instant.now().isBefore(deadline)) {
            // The newest first, down to the command. The server's answer names the command it
            // answers; another command's answer, or a notice of its own, is passed over.
            final JsonNode chunk =
                    admin.get(
                                    "/_matrix/client/v3/rooms/"
                                            + MatrixClient.segment(room)
                                            + "/messages?dir=b&limit=20")
                            .path("chunk");
            for (final JsonNode event : chunk) {
                if (sent.equals(event.path("event_id").asText())) {
                    break;
                }
                if ("m.room.message".equals(event.path("type").asText())
                        && !adminId.equals(event.path("sender").asText())
                        && sent.equals(
                                event.path("content")
                                        .path("m.relates_to")
                                        .path("m.in_reply_to")
                                        .path("event_id")
                                        .asText())) {
                    return new Reply(
                            sent,
                            event.path("event_id").asText(""),
                            event.path("content").path("body").asText(""));
                }
            }
            try {
                Thread.sleep(Limits.polling(CHECK_INTERVAL));
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new Failure(
                        Exit.TEMPORARY,
                        "interrupted while waiting for the homeserver's answer",
                        ex);
            }
        }
        throw new Failure(
                Exit.TEMPORARY,
                "the homeserver did not answer '"
                        + text.split(" ")[0]
                        + " "
                        + text.split(" ")[1]
                        + "' within "
                        + answerTimeout.toSeconds()
                        + " s");
    }

    /**
     * Every local account the homeserver lists, by id; a deactivated one it lists no more. The
     * answer holds them one a line in a code block, as many as it says it found.
     */
    List<String> users() throws Failure {
        return users(command("!admin users list-users"), adminId);
    }

    /**
     * The ids of an answer to {@code list-users}, refused whole unless every line is read: an
     * account passed over would be taken for one deactivated. The administrator is listed in every
     * answer read right.
     */
    static List<String> users(final String answer, final String adminId) throws Failure {
        final Matcher found = FOUND.matcher(answer);
        if (!found.matches()) {
            throw new Failure(Exit.PROTOCOL, "listing the accounts answered: " + firstLine(answer));
        }
        final List<String> ids = new ArrayList<>();
        for (final String line : found.group(2).lines().toList()) {
            if (!line.startsWith("@") || !ARGUMENT.matcher(line).matches()) {
                throw new Failure(
                        Exit.PROTOCOL,
                        "listing the accounts answered a line that is no user id: "
                                + firstLine(line));
            }
            ids.add(line);
        }
        if (ids.size() != Integer.parseInt(found.group(1)) || !ids.contains(adminId)) {
            throw new Failure(
                    Exit.PROTOCOL,
                    "listing the accounts answered "
                            + ids.size()
                            + " of the "
                            + found.group(1)
                            + " it found, "
                            + (ids.contains(adminId) ? "" : "not ")
                            + "with "
                            + adminId);
        }
        return ids;
    }

    void deactivate(final String userId) throws Failure {
        argument(userId);
        final String answer = command("!admin users deactivate " + userId);
        if (!answer.contains("has been deactivated")) {
            throw new Failure(
                    Exit.PROTOCOL, "deactivating " + userId + " answered: " + firstLine(answer));
        }
    }

    static void argument(final String value) throws Failure {
        if (!ARGUMENT.matcher(value).matches()) {
            // Never the value itself: one of them is a password.
            throw new Failure(
                    Exit.PROTOCOL,
                    "refused to put an argument of "
                            + value.length()
                            + " characters into an admin command: it is not one word");
        }
    }

    private static String firstLine(final String text) {
        final int end = text.indexOf('\n');
        return end < 0 ? text : text.substring(0, end);
    }
}
