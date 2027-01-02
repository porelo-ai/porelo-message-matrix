package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Who may sign in, register or open a room through the host's gate, and what is passed to the
 * homeserver, for one caller's connection: each request answered by the gate itself or forwarded.
 */
final class GateService {
    private static final String CLIENT = "/_matrix/client/";

    /** The gate's own requests for a conversation's room, never forwarded. */
    static final String CONVERSATION = CLIENT + "unstable/org.fuin.porelo/conversation/";

    static final String CLOSED = "ORG.FUIN.PORELO.CLOSED";

    private static final String NO_TOKEN = "the gate keeps no administrator token";

    static final String TASKS_LEFT = "ORG.FUIN.PORELO.TASKS_LEFT";

    /** Somebody else made the room under a conversation's alias; the error names its maker. */
    static final String FOREIGN_ROOM = "ORG.FUIN.PORELO.FOREIGN_ROOM";

    /** Refuses a login the host expelled, whose accounts are deactivated, for good. */
    static final String EXPELLED = "ORG.FUIN.PORELO.EXPELLED";

    private static final ObjectMapper JSON =
            new ObjectMapper()
                    .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /** The homeserver behind the gate, reached only by the homeserver account's private socket. */
    interface Backend extends GateConversations.Holder {
        GateResponse exchange(String token, Ask ask, @Nullable JsonNode body)
                throws Failure, IOException;

        Passed forward(GateRequest request, OutputStream out) throws Failure, IOException;

        /** A client of the homeserver itself, acting as {@code token}. */
        MatrixClient client(String token) throws Failure, IOException;

        /** The caller's own login, sent on as it was read. */
        GateResponse passwordLogin(GateRequest request) throws Failure, IOException;
    }

    /**
     * One request of the caller's: what the gate decides on, its query's {@code username} and
     * {@code redirectUrl}, and {@code wire}, the request as it was read, which only a forward sends
     * on.
     */
    record Request(
            String method,
            String path,
            String host,
            String origin,
            @Nullable String fetchSite,
            String token,
            String username,
            String redirectUrl,
            byte[] body,
            GateRequest wire) {

        /** Every part is the one {@code wire} holds, so what is decided on is what is forwarded. */
        Request {
            if (!method.equals(wire.method())
                    || !path.equals(wire.path())
                    || !host.equals(wire.host())
                    || !origin.equals(wire.origin())
                    || !java.util.Objects.equals(fetchSite, wire.fetchSite())
                    || !token.equals(wire.token())
                    || !username.equals(wire.parameter("username"))
                    || !redirectUrl.equals(wire.parameter("redirectUrl"))
                    || !java.util.Arrays.equals(body, wire.body())) {
                throw new IllegalArgumentException("a request differs from the request read");
            }
        }

        /** The request as it was read, with the parts the gate decides on taken from it. */
        static Request of(final GateRequest wire) {
            return new Request(
                    wire.method(),
                    wire.path(),
                    wire.host(),
                    wire.origin(),
                    wire.fetchSite(),
                    wire.token(),
                    wire.parameter("username"),
                    wire.parameter("redirectUrl"),
                    wire.body(),
                    wire);
        }

        /** Names neither the token nor the body, which may carry a password. */
        @Override
        public String toString() {
            return "Request[" + method + " " + path + "]";
        }
    }

    /** What the gate answers a request: a response of its own, or the homeserver's. */
    sealed interface Answer {

        /** The gate's own response. */
        record Own(GateResponse response) implements Answer {}

        /** The request passed to the homeserver, whose answer {@code copy} writes as it comes. */
        record Forwarded(Forward copy) implements Answer {}
    }

    /** Copies the homeserver's answer to a forwarded request, and says what it was. */
    @FunctionalInterface
    interface Forward {
        Passed to(OutputStream out) throws Failure, IOException;
    }

    /** The status of an answer passed on, and a refusal's errcode where it names one. */
    record Passed(int status, String errcode) {}

    /** An answer that ended while it was passed on: the client has read a part of it already. */
    static final class BrokenOff extends IOException {
        private static final long serialVersionUID = 1L;

        private final int status;

        BrokenOff(final int status, final IOException cause) {
            super("the answer broke off: " + cause.getMessage(), cause);
            this.status = status;
        }

        int status() {
            return status;
        }
    }

    private final String login;
    private final Path home;
    private final Path group;
    private final Backend backend;
    private final GateLoginTokens tokens;

    /** The hashes of the last 64 tokens the homeserver named an account of the caller's for. */
    private final Set<String> bound = new LinkedHashSet<>();

    /**
     * For the caller {@code login}, with the homeserver's directory {@code home}, which holds the
     * gate's own and the expelled logins, and {@code group}, the file that names who is admitted.
     */
    GateService(
            final String login,
            final Path home,
            final Path group,
            final Backend backend,
            final GateLoginTokens tokens) {
        this.login = login;
        this.home = home;
        this.group = group;
        this.backend = backend;
        this.tokens = tokens;
    }

    /** The gate's answer to one request of the caller's. */
    Answer answer(final Request request) throws IOException, Failure {
        final GateResponse own = decide(request);
        if (own == null) {
            return new Answer.Forwarded(out -> backend.forward(request.wire(), out));
        }
        return new Answer.Own(own);
    }

    private Path directory() {
        return home.resolve("gate");
    }

    private @Nullable GateResponse decide(final Request request) throws IOException, Failure {
        // A browser page whose name was pointed at this machine's loopback reaches a forwarded
        // socket like a client of its own; only a loopback name is a client's.
        if (!GateRules.hostAllowed(request.host())) {
            return GateResponse.error(400, "M_UNRECOGNIZED");
        }
        if (!GateRules.originAllowed(request.origin(), request.host())) {
            return forbidden();
        }
        // No answer of the gate's own is framed for a request that takes none.
        if (request.method().equals("HEAD")) {
            return GateResponse.error(400, "M_UNRECOGNIZED");
        }
        final boolean expelled =
                !Files.notExists(
                        home.resolve(Expel.DIRECTORY)
                                .resolve(GateRules.login(login) ? login : ".invalid"),
                        LinkOption.NOFOLLOW_LINKS);
        final String membership;
        try {
            membership = Files.readString(group);
        } catch (final IOException ex) {
            return forbidden();
        }
        if (!GateRules.admitted(login, membership, expelled)) {
            // Said only of a record that is there: any other refusal may end again.
            return GateRules.login(login)
                            && Files.exists(
                                    home.resolve(Expel.DIRECTORY).resolve(login),
                                    LinkOption.NOFOLLOW_LINKS)
                    ? GateResponse.expelled(login)
                    : forbidden();
        }
        // Over an open port every account acts past the gate, also once its login is locked: the
        // gate serves nobody while it is configured open, until gate --prepare closes it.
        if (GateFiles.portOpen(home)) {
            return forbidden();
        }
        final String path = request.path();
        final String method = request.method();
        final boolean wellKnown = method.equals("GET") && path.equals("/.well-known/matrix/client");
        if (!GateRules.clientPath(path) && !wellKnown) {
            return GateResponse.error(404, "M_UNRECOGNIZED");
        }
        // A browser asks before a request with a token; the question itself carries none.
        if (method.equals("OPTIONS")) {
            return GateResponse.preflight();
        }
        final String token = request.token();
        if (!token.isEmpty()) {
            final String hash = GateLoginTokens.hash(token);
            if (!bound.contains(hash)) {
                final GateResponse identity =
                        backend.exchange(token, Ask.of(MatrixRoutes.WHOAMI), null);
                if (identity.status() != 200) {
                    return identity;
                }
                final String id = identity.json().path("user_id").asText("");
                if (!id.startsWith("@") || !GateRules.belongs(id, login)) {
                    return forbidden();
                }
                if (bound.size() == 64) {
                    bound.remove(bound.iterator().next());
                }
                bound.add(hash);
            }
        }
        if (wellKnown) {
            final ObjectNode body = JSON.createObjectNode();
            body.putObject("m.homeserver").put("base_url", "http://" + request.host());
            return new GateResponse(200, body);
        }
        // What a client reads before signing in; Element asks whether the homeserver delegates
        // its sign-in, and takes the homeserver's answer.
        if (method.equals("GET")
                && List.of(
                                CLIENT + "versions",
                                CLIENT + "v1/auth_metadata",
                                CLIENT + "unstable/org.matrix.msc2965/auth_issuer")
                        .contains(path)) {
            return null;
        }
        final String endpoint = endpoint(path);
        if (method.equals("GET")
                && (path.equals(CLIENT + "v3/login") || path.equals(CLIENT + "r0/login"))) {
            final ObjectNode body = JSON.createObjectNode();
            final var flows = body.putArray("flows");
            flows.addObject()
                    .put("type", "m.login.sso")
                    .putArray("identity_providers")
                    .addObject()
                    .put("id", "porelo")
                    .put("name", "Your login on this host");
            // A password login stays for the transport's accounts, which do not ask; a person's
            // account has a password nobody knows, so Element is not shown a form for one.
            flows.addObject().put("type", "m.login.token");
            return new GateResponse(200, body);
        }
        if (method.equals("POST") && endpoint.equals("login")) {
            return login(request);
        }
        if (method.equals("POST") && endpoint.equals("register")) {
            return register(request);
        }
        // The transport asks before it registers; only about the caller's own names.
        if (method.equals("GET") && endpoint.equals("register/available")) {
            return GateRules.belongs(request.username(), login)
                    ? null
                    : GateResponse.error(400, "M_INVALID_USERNAME");
        }
        if (method.equals("GET")
                && (path.equals(CLIENT + "v3/login/sso/redirect")
                        || path.equals(CLIENT + "v3/login/sso/redirect/porelo"))) {
            return sso(request);
        }
        if (token.isEmpty()) {
            return GateResponse.error(401, "M_MISSING_TOKEN");
        }
        if (path.startsWith(CONVERSATION)) {
            return conversation(request, token);
        }
        return aliasRefusal(request, endpoint);
    }

    /**
     * A conversation's room opened or closed for the caller, asked by its Porelo's own account
     * alone: a task's token or a client's session changes no room here.
     */
    private GateResponse conversation(final Request request, final String token)
            throws IOException, Failure {
        final String verb = request.path().substring(CONVERSATION.length());
        if (!request.method().equals("POST") || !Set.of("open", "close").contains(verb)) {
            return GateResponse.error(404, "M_UNRECOGNIZED");
        }
        final JsonNode body;
        try {
            body = body(request.body());
        } catch (final IOException ex) {
            return GateResponse.error(400, "M_BAD_JSON");
        }
        final String project = body.path("project").asText("");
        final String name = body.path("conversation").asText("");
        if (!GateRules.project(project) || !Conversation.named(name)) {
            return GateResponse.error(400, "M_INVALID_PARAM");
        }
        final Administrator admin = administrator();
        final GateResponse identity = backend.exchange(token, Ask.of(MatrixRoutes.WHOAMI), null);
        if (identity.status() != 200) {
            return identity;
        }
        if (!identity.json()
                .path("user_id")
                .asText("")
                .equals("@porelo." + login + ":" + admin.server())) {
            return forbidden();
        }
        final GateConversations conversations =
                new GateConversations(
                        backend.client(admin.token()), "@porelo:" + admin.server(), login);
        final Conversation conversation = new Conversation(project, name);
        final GateConversations.Outcome outcome;
        // Two gates making one room, or one closing what another opens, go one after the other.
        synchronized (Gate.class) {
            try (var channel = GateFiles.lock(directory().resolve(".conversations.lock"));
                    var held = channel.lock()) {
                outcome =
                        verb.equals("open")
                                ? conversations.open(conversation, backend)
                                : conversations.close(conversation);
            }
        }
        return switch (outcome.state()) {
            case OPEN -> room(outcome);
            case CLOSED -> verb.equals("close") ? room(outcome) : GateResponse.error(409, CLOSED);
            case REFUSED -> forbidden();
            case FOREIGN -> {
                final String why = Refusal.clean(outcome.why(), List.of(admin.token(), token));
                yield GateResponse.error(403, FOREIGN_ROOM, why).because(why);
            }
            case TASKS_LEFT -> GateResponse.error(409, TASKS_LEFT);
            case MISSING -> GateResponse.error(404, "M_NOT_FOUND");
        };
    }

    private static GateResponse room(final GateConversations.Outcome outcome) {
        return new GateResponse(200, JSON.createObjectNode().put("room_id", outcome.room()));
    }

    private static String endpoint(final String path) {
        if (!path.startsWith(CLIENT)) {
            return "";
        }
        final int slash = path.indexOf('/', CLIENT.length());
        // The homeserver routes a path with a trailing slash as the one without.
        String endpoint = slash < 0 ? "" : path.substring(slash + 1);
        while (endpoint.endsWith("/")) {
            endpoint = endpoint.substring(0, endpoint.length() - 1);
        }
        return endpoint;
    }

    private GateResponse login(final Request request) throws IOException, Failure {
        final JsonNode body;
        try {
            body = body(request.body());
        } catch (final IOException ex) {
            return GateResponse.error(400, "M_BAD_JSON");
        }
        final String type = body.path("type").asText("");
        if (type.equals("m.login.password")) {
            final String user =
                    body.path("identifier").path("user").asText(body.path("user").asText(""));
            if (!GateRules.belongs(user, login)
                    || body.has("user") && !GateRules.belongs(body.path("user").asText(""), login)
                    || body.has("identifier")
                            && (!body.path("identifier")
                                    .path("type")
                                    .asText("")
                                    .equals("m.id.user"))) {
                return forbidden();
            }
            return checkedLogin(backend.passwordLogin(request.wire()));
        }
        if (type.equals("m.login.token")) {
            if (!tokens.consume(body.path("token").asText(""), login)) {
                return forbidden();
            }
            final Administrator admin = administrator();
            final GateResponse issued =
                    backend.exchange(
                            admin.token(),
                            Ask.of(MatrixRoutes.LOGIN_AS, "@" + login + ":" + admin.server()),
                            JSON.createObjectNode());
            if (issued.status() != 200) {
                return unavailable("signing the login in", issued);
            }
            final String token = issued.json().path("access_token").asText("");
            if (token.isEmpty()) {
                throw new IOException("homeserver answered no login token");
            }
            final GateResponse identity =
                    backend.exchange(token, Ask.of(MatrixRoutes.WHOAMI), null);
            if (identity.status() != 200
                    || !identity.json()
                            .path("user_id")
                            .asText("")
                            .equals("@" + login + ":" + admin.server())) {
                backend.exchange(token, Ask.of(MatrixRoutes.LOGOUT), JSON.createObjectNode());
                return forbidden()
                        .because(
                                "the session made is not the login's: whoami answered "
                                        + identity.refusal());
            }
            final GateResponse refused = marked(token, "@" + login + ":" + admin.server());
            if (refused != null) {
                return refused;
            }
            final ObjectNode answer =
                    session(((ObjectNode) identity.json()).deepCopy().put("access_token", token));
            answer.put("home_server", admin.server());
            return new GateResponse(200, answer);
        }
        return GateResponse.error(400, "M_UNKNOWN");
    }

    /**
     * The person's session {@code token} with recovery and key storage marked off, or the
     * homeserver's refusal; a session whose marks failed is ended, so nobody holds it unmarked.
     */
    private @Nullable GateResponse marked(final String token, final String id)
            throws IOException, Failure {
        final GateResponse refused;
        if (token.isEmpty()) {
            throw new IOException("homeserver answered a session without a token");
        }
        try {
            refused = recoveryOff(token, id);
        } catch (final IOException | Failure | RuntimeException ex) {
            try {
                end(token);
            } catch (final IOException | Failure | RuntimeException again) {
                ex.addSuppressed(again);
            }
            throw ex;
        }
        if (refused != null) {
            end(token);
        }
        return refused;
    }

    /** Ends a session the person was never given; one the homeserver keeps fails the sign-in. */
    private void end(final String token) throws IOException, Failure {
        final GateResponse ended =
                backend.exchange(token, Ask.of(MatrixRoutes.LOGOUT), JSON.createObjectNode());
        if (ended.status() != 200) {
            throw new IOException("homeserver kept a session the gate ended: " + ended.refusal());
        }
    }

    /**
     * Marks recovery and key storage off in the account {@code id}, as the account itself with
     * {@code token}, so Element asks nothing about them in a room nobody encrypts: the homeserver's
     * refusal, or null once every mark stands.
     */
    private @Nullable GateResponse recoveryOff(final String token, final String id)
            throws IOException, Failure {
        final List<Map.Entry<String, ObjectNode>> marks =
                List.of(
                        Map.entry(
                                "io.element.recovery",
                                JSON.createObjectNode().put("enabled", false)),
                        Map.entry("m.key_backup", JSON.createObjectNode().put("enabled", false)),
                        Map.entry(
                                "m.org.matrix.custom.backup_disabled",
                                JSON.createObjectNode().put("disabled", true)));
        for (final Map.Entry<String, ObjectNode> mark : marks) {
            final GateResponse written =
                    backend.exchange(
                            token,
                            Ask.of(MatrixRoutes.SET_ACCOUNT_DATA, id, mark.getKey()),
                            mark.getValue());
            if (written.status() != 200) {
                return written;
            }
        }
        return null;
    }

    private GateResponse checkedLogin(final GateResponse response) throws IOException, Failure {
        if (response.status() != 200) {
            return response;
        }
        final JsonNode body = response.json();
        if (!body.path("user_id").asText("").startsWith("@")
                || !GateRules.belongs(body.path("user_id").asText(""), login)) {
            final String token = body.path("access_token").asText("");
            if (!token.isEmpty()) {
                backend.exchange(token, Ask.of(MatrixRoutes.LOGOUT), JSON.createObjectNode());
            }
            return forbidden();
        }
        // The person's own account is marked at every sign-in; a task's is the transport's alone.
        final String id = body.path("user_id").asText("");
        if (GateRules.localpart(id).equals(login)) {
            final GateResponse refused = marked(body.path("access_token").asText(""), id);
            if (refused != null) {
                return refused;
            }
        }
        return response;
    }

    private GateResponse register(final Request request) throws IOException, Failure {
        final JsonNode body;
        try {
            body = body(request.body());
        } catch (final IOException ex) {
            return GateResponse.error(400, "M_BAD_JSON");
        }
        final String username = body.path("username").asText("");
        if (!GateRules.belongs(username, login)) {
            return GateResponse.error(400, "M_INVALID_USERNAME");
        }
        if (!Files.exists(directory().resolve("admin-token"), LinkOption.NOFOLLOW_LINKS)) {
            return forbidden().because(NO_TOKEN);
        }
        final Administrator admin = administrator();
        if (username.startsWith("@")
                && !username.equals("@" + GateRules.localpart(username) + ":" + admin.server())) {
            return GateResponse.error(400, "M_INVALID_USERNAME");
        }
        final String localpart = GateRules.localpart(username);
        final GateResponse available = availability(admin, localpart);
        if (available.status() != 200) {
            return available;
        }
        if (body.has("password")
                && (!body.path("password").isTextual()
                        || body.path("password").asText().isEmpty())) {
            return GateResponse.error(400, "M_BAD_JSON");
        }
        if (!body.has("password") || !body.hasNonNull("auth")) {
            final ObjectNode uia = JSON.createObjectNode();
            uia.putArray("flows").addObject().putArray("stages").add("m.login.dummy");
            uia.putObject("params");
            uia.put("session", "porelo-gate");
            return new GateResponse(401, uia);
        }
        if (!body.path("auth").path("type").asText("").equals("m.login.dummy")) {
            return GateResponse.error(400, "M_BAD_JSON");
        }
        final GateResponse created = create(admin, localpart, body.path("password").asText());
        if (created.status() != 200 && created.status() != 201) {
            return created;
        }
        final ObjectNode credentials =
                JSON.createObjectNode()
                        .put("type", "m.login.password")
                        .put("password", body.path("password").asText());
        credentials.putObject("identifier").put("type", "m.id.user").put("user", localpart);
        final GateResponse response =
                checkedLogin(backend.exchange("", Ask.of(MatrixRoutes.LOGIN), credentials));
        return response.status() == 200
                ? new GateResponse(200, session(response.json()))
                : response;
    }

    private GateResponse sso(final Request request) throws IOException, Failure {
        final String redirect = request.redirectUrl();
        // A sign-in is a navigation, which sends no Origin; a page that fetches could read the
        // token.
        if (!request.origin().isEmpty()
                || !GateRules.startedHere(request.fetchSite())
                || !GateRules.redirectAllowed(redirect, request.host())) {
            return GateResponse.error(400, "M_INVALID_PARAM");
        }
        final Administrator admin = administrator();
        final GateResponse available = availability(admin, login);
        if (available.status() == 200) {
            final GateResponse created = create(admin, login, Accounts.secret());
            // Made meanwhile, by another sign-in or by the host's helper naming it: theirs either
            // way.
            if (created.status() != 200 && created.status() != 201 && !inUse(created)) {
                return created;
            }
        } else if (available.status() != 400
                || !available.json().path("errcode").asText("").equals("M_USER_IN_USE")) {
            return available;
        }
        final String token = tokens.issue(login);
        final int fragment = redirect.indexOf('#');
        final String base = fragment < 0 ? redirect : redirect.substring(0, fragment);
        final String suffix = fragment < 0 ? "" : redirect.substring(fragment);
        return GateResponse.redirect(
                base + (base.contains("?") ? "&" : "?") + "loginToken=" + token + suffix);
    }

    private static boolean inUse(final GateResponse answer) throws IOException {
        return answer.status() == 400
                && answer.json().path("errcode").asText("").equals("M_USER_IN_USE");
    }

    private GateResponse availability(final Administrator admin, final String localpart)
            throws IOException, Failure {
        final GateResponse answer =
                backend.exchange(
                        admin.token(),
                        Ask.of(MatrixRoutes.USERNAME_AVAILABLE).with("username", localpart),
                        null);
        if (answer.status() == 200 && !answer.json().path("available").asBoolean(false)) {
            return GateResponse.error(400, "M_USER_IN_USE");
        }
        if (answer.status() == 400
                && answer.json().path("errcode").asText("").equals("M_USER_IN_USE")) {
            return GateResponse.error(400, "M_USER_IN_USE");
        }
        return answer.status() == 200
                ? answer
                : unavailable("asking whether " + localpart + " is free", answer);
    }

    /** What the administrator's API says is the gate's log's to know, not the caller's. */
    private static GateResponse unavailable(final String what, final GateResponse answer) {
        return GateResponse.error(502, "M_UNKNOWN").because(what + " answered " + answer.refusal());
    }

    private GateResponse create(
            final Administrator admin, final String localpart, final String password)
            throws IOException, Failure {
        // Different gate processes must not turn a concurrent registration into a password reset;
        // within one process the monitor is Gate's, which the host's helper naming accounts holds
        // too.
        synchronized (Gate.class) {
            try (var channel = GateFiles.lock(GateFiles.usersLock(directory()));
                    var held = channel.lock()) {
                final GateResponse free = availability(admin, localpart);
                if (free.status() != 200) {
                    return free;
                }
                final GateResponse created =
                        backend.exchange(
                                admin.token(),
                                Ask.of(
                                        MatrixRoutes.SET_USER,
                                        "@" + localpart + ":" + admin.server()),
                                JSON.createObjectNode().put("password", password));
                return created.status() == 200 || created.status() == 201
                        ? created
                        : unavailable("making the account " + localpart, created);
            }
        }
    }

    private @Nullable GateResponse aliasRefusal(final Request request, final String endpoint) {
        String alias = "";
        if (request.method().equals("POST") && endpoint.equals("createRoom")) {
            try {
                alias = body(request.body()).path("room_alias_name").asText("");
            } catch (final IOException ex) {
                return GateResponse.error(400, "M_BAD_JSON");
            }
        } else if (request.method().equals("PUT") && endpoint.startsWith("directory/room/")) {
            final String full = endpoint.substring("directory/room/".length());
            final int colon = full.indexOf(':');
            if (!full.startsWith("#") || colon < 2) {
                return forbidden();
            }
            alias = full.substring(1, colon);
        }
        return GateRules.aliasAllowed(alias) ? null : forbidden();
    }

    private record Administrator(String token, String server) {
        @Override
        public String toString() {
            return "Administrator";
        }
    }

    private Administrator administrator() throws IOException, Failure {
        final Path file = directory().resolve("admin-token");
        final String token;
        try {
            token = GateFiles.readToken(file);
        } catch (final NoSuchFileException ex) {
            throw new IOException(NO_TOKEN, ex);
        } catch (final IOException ex) {
            throw new IOException(
                    "the gate's administrator token cannot be read: "
                            + (ex.getMessage() == null
                                    ? ex.getClass().getSimpleName()
                                    : ex.getMessage()),
                    ex);
        }
        final GateResponse identity = backend.exchange(token, Ask.of(MatrixRoutes.WHOAMI), null);
        if (identity.status() != 200) {
            throw new IOException(
                    "the homeserver did not take the gate's administrator token: whoami answered "
                            + identity.refusal());
        }
        final String id = identity.json().path("user_id").asText("");
        if (!id.startsWith("@porelo:") || id.length() <= "@porelo:".length()) {
            throw new IOException("the gate token is not the administrator's");
        }
        return new Administrator(token, id.substring("@porelo:".length()));
    }

    private static ObjectNode session(final JsonNode body) throws IOException {
        final ObjectNode answer = JSON.createObjectNode();
        for (final String key : List.of("user_id", "access_token", "device_id")) {
            if (!body.path(key).isTextual() || body.path(key).asText().isEmpty()) {
                throw new IOException("homeserver answered an incomplete session");
            }
            answer.put(key, body.path(key).asText());
        }
        return answer;
    }

    private static JsonNode body(final byte[] request) throws IOException {
        final JsonNode body = JSON.readTree(request);
        if (body == null || !body.isObject()) {
            throw new IOException("request body is not a JSON object");
        }
        return body;
    }

    private static GateResponse forbidden() {
        return GateResponse.error(403, "M_FORBIDDEN");
    }
}
