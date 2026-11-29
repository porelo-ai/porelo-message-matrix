package org.fuin.porelo.message.matrix;

/**
 * The name a task's account shows in the room and its direct chats, changed. Only the name a client
 * shows changes; the account's id, and so every address Porelo keeps, stays, and so does the token,
 * which enrolling again would replace.
 */
final class RenameService {

    private final MatrixClient client;

    RenameService(final MatrixClient client) {
        this.client = client;
    }

    /** Puts {@code nickname}, already checked as a display name, on the account's own profile. */
    void rename(final String nickname) throws Failure {
        client.put(
                "/_matrix/client/v3/profile/"
                        + MatrixClient.segment(Accounts.whoami(client))
                        + "/displayname",
                MatrixClient.JSON.createObjectNode().put("displayname", nickname));
    }
}
