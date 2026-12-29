package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.fuin.porelo.forge.http.Route;
import org.jspecify.annotations.Nullable;

/**
 * Making and finding accounts on a homeserver. A password is made here, used once to log in or
 * handed to a person once, and never kept: what Porelo keeps is the account's token.
 */
final class Accounts {

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String DUMMY_STAGE = "m.login.dummy";

    private static final String TOKEN_STAGE = "m.login.registration_token";

    /** The one device Porelo keeps an account's token under: a new sign-in to it ends the last. */
    private static final String DEVICE = "PORELO";

    /** An account's id and its token. */
    record Session(String userId, String accessToken) {

        @Override
        public String toString() {
            return "Session[" + userId + "]";
        }
    }

    private Accounts() {}

    private static final String ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    /**
     * 32 letters and digits, about 190 bits. Nothing else: a password goes into an admin-room
     * command, whose parser takes one starting with {@code -} for an option of its own.
     */
    static String password() {
        final StringBuilder password = new StringBuilder(32);
        for (int i = 0; i < 32; i++) {
            password.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return password.toString();
    }

    /**
     * 32 random bytes, 256 bits, as base64url without padding: the secret a person keeps on this
     * machine's homeserver to derive the passwords of their conversations' accounts.
     */
    static String secret() {
        final byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Derives the password of {@code localpart} from the person's {@code secret}, so every
     * lifecycle verb for that login can act as its own accounts without keeping each password.
     */
    static String password(final String secret, final String localpart) {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of()
                    .formatHex(mac.doFinal(localpart.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("HmacSHA256 could not be initialized", ex);
        }
    }

    /** Whether nobody has this name yet. */
    static boolean available(final MatrixClient anybody, final String localpart) throws Failure {
        final MatrixClient.Answer answer =
                anybody.exchange(
                        Ask.of(MatrixRoutes.REGISTER_AVAILABLE).with("username", localpart), null);
        if (answer.status() == 200) {
            return answer.body().path("available").asBoolean(false);
        }
        if ("M_USER_IN_USE".equals(answer.errcode())) {
            return false;
        }
        throw new Failure(
                answer.status() == 429 || answer.status() >= 500 ? Exit.TEMPORARY : Exit.PROTOCOL,
                "asking whether '" + localpart + "' is free answered " + answer.refusal());
    }

    /**
     * Registers through the gate without a token, or completes the token challenge of the
     * homeserver behind it. A host's gate, on a socket or a {@code *.localhost}, is never handed a
     * token; only the gate's own homeserver is, on a socket whose listener the client checks.
     */
    static Session register(
            final MatrixClient anybody,
            final String localpart,
            final String password,
            final String registrationToken)
            throws Failure {
        final ObjectNode request =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("username", localpart)
                        .put("password", password)
                        .put("device_id", DEVICE)
                        .put("inhibit_login", false);
        final long started = System.nanoTime();
        final MatrixClient.Answer first;
        try {
            first = registering(anybody, localpart, request);
        } catch (final Failure failure) {
            return taken(anybody, localpart, password, failure, started);
        }
        if (registrationToken.isEmpty() && first.status() == 200) {
            return session(first);
        }
        if (first.status() != 401 || !first.body().path("session").isTextual()) {
            throw refused("registering " + localpart, first);
        }
        final ObjectNode auth =
                request.putObject("auth").put("session", first.body().path("session").asText());
        // A host's gate asks only for the dummy stage: who registers is the caller's login.
        if (offersDummyAlone(first)) {
            auth.put("type", DUMMY_STAGE);
        } else if (Settings.hosted(anybody.config().homeserver()) && !anybody.checksListener()) {
            throw new Failure(
                    Exit.CONFIG,
                    "the homeserver on "
                            + anybody.config().homeserver()
                            + " is no host's gate: it offers no registration by the dummy stage");
        } else if (!registrationToken.isEmpty() && offers(first, TOKEN_STAGE)) {
            auth.put("type", TOKEN_STAGE).put("token", registrationToken);
        } else if (!registrationToken.isEmpty()) {
            throw refused("registering " + localpart + ", whose challenge asks no token", first);
        } else if (offers(first, TOKEN_STAGE)) {
            throw new Failure(
                    Exit.CONFIG,
                    "the homeserver registers only with a token, and none is known for it");
        } else {
            auth.put("type", DUMMY_STAGE);
        }
        final long again = System.nanoTime();
        final MatrixClient.Answer second;
        try {
            second = registering(anybody, localpart, request);
        } catch (final Failure failure) {
            return taken(anybody, localpart, password, failure, again);
        }
        if (second.status() != 200) {
            throw refused("registering " + localpart, second);
        }
        return session(second);
    }

    private static MatrixClient.Answer registering(
            final MatrixClient anybody, final String localpart, final ObjectNode request)
            throws Failure {
        final MatrixClient.Answer answer = anybody.exchange(Ask.of(MatrixRoutes.REGISTER), request);
        if (answer.status() >= 500) {
            throw new MatrixClient.ServerFailed(
                    "registering " + localpart + " answered " + answer.refusal());
        }
        return answer;
    }

    /**
     * The session of an account whose registration failed or was not answered, but made it: its
     * password, which nobody else has, signs in. The one way to ask, so it is tried again like a
     * read.
     */
    private static Session taken(
            final MatrixClient anybody,
            final String localpart,
            final String password,
            final Failure failure,
            final long started)
            throws Failure {
        return anybody.found(
                Ask.of(MatrixRoutes.REGISTER),
                failure,
                started,
                () -> {
                    final MatrixClient.Answer login =
                            anybody.exchangeRepeated(
                                    Ask.of(MatrixRoutes.LOGIN),
                                    loginRequest(localpart, password).put("device_id", DEVICE));
                    if (login.status() == 200) {
                        return session(login);
                    }
                    if (login.status() == 403) {
                        if (failure instanceof MatrixClient.ServerFailed) {
                            return null;
                        }
                        // Not answered at all, so it may still be made.
                        throw new Failure(
                                Exit.TEMPORARY,
                                "the homeserver knows no such account yet: " + login.refusal());
                    }
                    throw refused("logging in as " + localpart, login);
                });
    }

    private static boolean offers(final MatrixClient.Answer challenge, final String stage) {
        return challenge
                .body()
                .path("flows")
                .valueStream()
                .flatMap(flow -> flow.path("stages").valueStream())
                .anyMatch(offered -> stage.equals(offered.asText()));
    }

    /**
     * A flow's stages are all to be done in turn, so only a flow of this one stage asks no more.
     */
    private static boolean offersDummyAlone(final MatrixClient.Answer challenge) {
        return challenge
                .body()
                .path("flows")
                .valueStream()
                .map(flow -> flow.path("stages"))
                .anyMatch(
                        stages -> stages.size() == 1 && DUMMY_STAGE.equals(stages.get(0).asText()));
    }

    /** Signs in as a device of its own, which leaves every other session as it is. */
    static Session login(final MatrixClient anybody, final String localpart, final String password)
            throws Failure {
        return login(anybody, localpart, loginRequest(localpart, password));
    }

    /**
     * Signs in once, as Porelo's one device, and ends every other session: that device's earlier
     * token in the same request, and the other devices with the password, since a homeserver allows
     * an account few sign-ins. Where it refuses this one, every session is as before.
     */
    static Session renew(final MatrixClient anybody, final String localpart, final String password)
            throws Failure {
        final Session session =
                login(
                        anybody,
                        localpart,
                        loginRequest(localpart, password).put("device_id", DEVICE));
        endOtherDevices(anybody.as(session.accessToken()), localpart, password);
        return session;
    }

    private static void endOtherDevices(
            final MatrixClient account, final String localpart, final String password)
            throws Failure {
        final ObjectNode request = MatrixClient.JSON.createObjectNode();
        final ArrayNode others = request.putArray("devices");
        final JsonNode devices = account.get(Ask.of(MatrixRoutes.DEVICES)).path("devices");
        if (!devices.isArray()) {
            throw unnamed(localpart);
        }
        for (final JsonNode device : devices) {
            final String id = device.path("device_id").asText("");
            if (id.isEmpty()) {
                throw unnamed(localpart);
            }
            if (!DEVICE.equals(id)) {
                others.add(id);
            }
        }
        if (others.isEmpty()) {
            return;
        }
        MatrixClient.Answer answer = account.exchange(Ask.of(MatrixRoutes.DELETE_DEVICES), request);
        if (answer.status() == 401 && answer.body().path("flows").isArray()) {
            final ObjectNode auth = loginRequest(localpart, password);
            // A challenge may name no session.
            if (answer.body().path("session").isTextual()) {
                auth.put("session", answer.body().path("session").asText());
            }
            request.set("auth", auth);
            answer = account.exchange(Ask.of(MatrixRoutes.DELETE_DEVICES), request);
        }
        if (answer.status() != 200) {
            throw refused("ending the other sessions of " + localpart, answer);
        }
    }

    /** A session that cannot be named cannot be ended, so its token may still be valid. */
    private static Failure unnamed(final String localpart) {
        return new Failure(
                Exit.PROTOCOL, "the homeserver does not name the devices of " + localpart);
    }

    private static Session login(
            final MatrixClient anybody, final String localpart, final ObjectNode request)
            throws Failure {
        final MatrixClient.Answer answer = anybody.exchange(Ask.of(MatrixRoutes.LOGIN), request);
        if (answer.status() != 200) {
            throw refused("logging in as " + localpart, answer);
        }
        return session(answer);
    }

    private static ObjectNode loginRequest(final String localpart, final String password) {
        final ObjectNode request =
                MatrixClient.JSON
                        .createObjectNode()
                        .put("type", "m.login.password")
                        .put("password", password);
        request.putObject("identifier").put("type", "m.id.user").put("user", localpart);
        return request;
    }

    /**
     * Logged in with its password as its one session: every other one logged out first, so a token
     * lost to Porelo, or restored with a copy, is valid no more.
     */
    static Session alone(final MatrixClient anybody, final String localpart, final String password)
            throws Failure {
        logoutAll(anybody, localpart, password);
        return login(anybody, localpart, password);
    }

    /** Logs in as the account and ends every session, including the one just made. */
    static void logoutAll(final MatrixClient anybody, final String localpart, final String password)
            throws Failure {
        final Session session = login(anybody, localpart, password);
        logoutAll(anybody.as(session.accessToken()));
    }

    private static void logoutAll(final MatrixClient account) throws Failure {
        end(account, MatrixRoutes.LOGOUT_ALL);
    }

    /** Ends this one session of the account. */
    static void logout(final MatrixClient account) throws Failure {
        end(account, MatrixRoutes.LOGOUT);
    }

    private static void end(final MatrixClient account, final Route route) throws Failure {
        account.postOnce(
                Ask.of(route),
                MatrixClient.JSON.createObjectNode(),
                () ->
                        ProjectAccounts.unknownToken(
                                        account.exchange(Ask.of(MatrixRoutes.WHOAMI), null))
                                ? "ended"
                                : null);
    }

    /**
     * Leaves {@code room} as {@code localpart} and then ends every session of it, so earlier tokens
     * are refused while the name can be used again. It acts with {@code keptToken} while that is
     * the account's, and renews it, with one sign-in, only where it is not: a homeserver allows an
     * account few sign-ins, and one it refuses here leaves the account as it was. A run cut short
     * after a renewal leaves a member, which the next run finds, or a session whose token nobody
     * keeps; one cut short with {@code keptToken} is finished with it.
     */
    static void retire(
            final MatrixClient anybody,
            final String localpart,
            final String password,
            final @Nullable String keptToken,
            final String room)
            throws Failure {
        final Session kept = ProjectAccounts.kept(anybody, localpart, keptToken);
        final Session session = kept == null ? renew(anybody, localpart, password) : kept;
        final MatrixClient asAccount = anybody.as(session.accessToken());
        final MatrixClient.Answer leave =
                asAccount.exchange(
                        Ask.of(MatrixRoutes.LEAVE, room), MatrixClient.JSON.createObjectNode());
        // Already out of the room on a second retire is done, not a failure.
        if (leave.status() != 200 && leave.status() != 403 && leave.status() != 404) {
            throw refused("leaving " + room + " as " + localpart, leave);
        }
        logoutAll(asAccount);
    }

    /** The account's own id, or null when the homeserver does not know the token. */
    static String whoami(final MatrixClient account) throws Failure {
        return account.get(Ask.of(MatrixRoutes.WHOAMI)).path("user_id").asText("");
    }

    private static Session session(final MatrixClient.Answer answer) throws Failure {
        final String userId = answer.body().path("user_id").asText("");
        final String token = answer.body().path("access_token").asText("");
        if (userId.isEmpty() || token.isEmpty()) {
            throw new Failure(
                    Exit.PROTOCOL, "the homeserver made an account but named no id or token");
        }
        return new Session(userId, token);
    }

    /** The failure for a refusal, its exit code telling whether trying again can help. */
    static Failure refused(final String what, final MatrixClient.Answer answer) {
        final int status = answer.status();
        final int exit =
                status == 429 || status >= 500
                        ? Exit.TEMPORARY
                        : status == 401 || status == 403 ? Exit.NOT_PERMITTED : Exit.PROTOCOL;
        return new Failure(exit, what + " answered " + answer.refusal());
    }
}
