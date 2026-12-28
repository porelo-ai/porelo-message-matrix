package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Retry;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.forge.http.Sent;
import org.jspecify.annotations.Nullable;

/**
 * The few client-API calls the transport makes, each turned into a JSON answer or a {@link Failure}
 * whose exit code says whether Porelo should try again.
 */
final class MatrixClient {

    static final ObjectMapper JSON = new ObjectMapper();

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);

    private static final int TRIES = 4;

    private static final Duration FIRST_WAIT = Duration.ofSeconds(1);

    private static final Duration LONGEST_WAIT = Duration.ofSeconds(60);

    /** What is left for the last try of a request whose time is all but over. */
    private static final Duration SHORTEST = Duration.ofMillis(1);

    private final Config config;

    private final Wire wire;

    private final HttpObserver observer;

    private final List<Path> tables;
    private final @Nullable UserPrincipal socketOwner;

    private final ClientPort clientPort;

    MatrixClient(final Config config) throws Failure {
        this(config, Listener.TABLES);
    }

    /** With the kernel's socket tables read from {@code tables}, so a test can give its own. */
    MatrixClient(final Config config, final List<Path> tables) throws Failure {
        this(config, tables, ClientPort.own());
    }

    /** With this account's own client port as {@code clientPort} knows it. */
    MatrixClient(final Config config, final List<Path> tables, final ClientPort clientPort)
            throws Failure {
        this(config, tables, null, Observation.observer(), clientPort);
    }

    MatrixClient(
            final Config config, final List<Path> tables, final @Nullable UserPrincipal socketOwner)
            throws Failure {
        this(config, tables, socketOwner, Observation.observer());
    }

    /** With who is told of each request. */
    MatrixClient(
            final Config config,
            final List<Path> tables,
            final @Nullable UserPrincipal socketOwner,
            final HttpObserver observer)
            throws Failure {
        this(config, tables, socketOwner, observer, ClientPort.own());
    }

    private MatrixClient(
            final Config config,
            final List<Path> tables,
            final @Nullable UserPrincipal socketOwner,
            final HttpObserver observer,
            final ClientPort clientPort)
            throws Failure {
        this.clientPort = clientPort;
        this.config = config;
        this.observer = observer;
        this.tables = tables;
        this.socketOwner = socketOwner;
        if ("unix".equals(config.homeserver().getScheme())) {
            this.wire =
                    new SocketWire(
                            Path.of(config.homeserver().getPath()),
                            connectTimeout(),
                            socketOwner,
                            observer);
            return;
        }
        // A redirect would carry the token to wherever the homeserver points, so none is followed.
        final HttpClient.Builder builder =
                HttpClient.newBuilder()
                        // The gate refuses the upgrade to HTTP/2 that is offered otherwise.
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(connectTimeout())
                        .followRedirects(HttpClient.Redirect.NEVER);
        final Http http = new Http(builder.build(), observer);
        this.wire =
                (route, request) -> {
                    try (Sent<byte[]> sent =
                            http.send(route, request, HttpResponse.BodyHandlers.ofByteArray())) {
                        return new Wire.Reply(
                                sent.response().statusCode(),
                                sent.response().body(),
                                new byte[0],
                                Refusal.retryAfter(sent.response().headers()));
                    }
                };
    }

    /**
     * A status and a JSON body, as the homeserver gave them - for the calls whose refusals are
     * answers. {@code refusal} is the status and what the homeserver said, without any secret, as a
     * failure's message or a log shows it.
     */
    record Answer(int status, JsonNode body, String refusal) {

        String errcode() {
            return body.path("errcode").asText("");
        }
    }

    Config config() {
        return config;
    }

    /** The same homeserver, acting as another account - or as nobody, with an empty token. */
    MatrixClient as(final String accessToken) throws Failure {
        return new MatrixClient(
                new Config(config.homeserver(), accessToken),
                tables,
                socketOwner,
                observer,
                clientPort);
    }

    /** Answers who a socket's listener must be before something it must not read goes out. */
    @FunctionalInterface
    interface ListenerOwner {
        UserPrincipal name() throws Failure;
    }

    /** The account this program runs as, which is who must listen on a gate's own socket. */
    static UserPrincipal runningAccount() throws Failure {
        try {
            return FileSystems.getDefault()
                    .getUserPrincipalLookupService()
                    .lookupPrincipalByName(System.getProperty("user.name"));
        } catch (final IOException ex) {
            throw new Failure(Exit.CONFIG, "this account cannot be named: " + ex.getMessage(), ex);
        }
    }

    /**
     * This client, refusing a socket's listener that is not {@code owner}'s, checked on the
     * connection that carries the request; a client over TCP is itself.
     */
    MatrixClient listenedToBy(final ListenerOwner owner) throws Failure {
        return overSocket()
                ? new MatrixClient(config, tables, owner.name(), observer, clientPort)
                : this;
    }

    /** Whether this client reaches its homeserver on a Unix socket. */
    boolean overSocket() {
        return "unix".equals(config.homeserver().getScheme());
    }

    /**
     * Whether this client refuses a socket's listener that is not the account it expects, as the
     * gate's client of its own homeserver does.
     */
    boolean checksListener() {
        return overSocket() && socketOwner != null;
    }

    /**
     * Sends and answers what came back, whatever its status; only an unreachable server is a
     * failure.
     */
    Answer exchange(final Ask ask, @Nullable final JsonNode body) throws Failure {
        return answer(tried(ask, body), body);
    }

    /**
     * Like {@link #exchange}, asked again as a read is, though the route is a write sent once: for
     * a look-up that has no other way, such as a login that shows whether an account was made.
     */
    Answer exchangeRepeated(final Ask ask, final JsonNode body) throws Failure {
        return answer(repeated(ask, body), body);
    }

    private Answer answer(final Wire.Reply response, final @Nullable JsonNode body) {
        JsonNode node;
        try {
            node = JSON.readTree(response.body());
        } catch (final IOException ex) {
            node = null;
        }
        return new Answer(
                response.statusCode(),
                node == null ? JSON.createObjectNode() : node,
                refusal(response, body));
    }

    /** The path as a message names it: a homeserver chooses the ids in it. */
    private String shown(final HttpRequest request) {
        return Refusal.clean(request.uri().getPath(), List.of(config.accessToken()));
    }

    /** What a refusal said, without this client's token and the secrets of the request's body. */
    String refusal(final Wire.Reply reply, final @Nullable JsonNode body) {
        return Refusal.of(reply, secrets(body));
    }

    private List<String> secrets(final @Nullable JsonNode body) {
        final List<String> secrets = new ArrayList<>(Refusal.secretsIn(body));
        secrets.add(config.accessToken());
        return secrets;
    }

    /**
     * An internal gate call whose refusal must retain the homeserver's complete HTTP answer. Sent
     * once: a person's client asks again by itself.
     */
    Wire.Reply rawExchange(final Ask ask, final @Nullable JsonNode body) throws Failure {
        return send(ask.route(), request(ask, body), body);
    }

    /**
     * Asks again what may be asked twice when the connection was lost or the homeserver failed, all
     * tries and waits within the time of one request. The last answer or failure is the caller's,
     * whatever it is.
     */
    private Wire.Reply tried(final Ask ask, final @Nullable JsonNode body) throws Failure {
        return ask.repeatable() ? repeated(ask, body) : rawExchange(ask, body);
    }

    private Wire.Reply repeated(final Ask ask, final @Nullable JsonNode body) throws Failure {
        final Duration whole = requestTimeout();
        final Retry.Pause pause = FailedTries.pause();
        final long started = pause.nanoTime();
        final long[] tryStarted = new long[1];
        try {
            return new Retry(
                            Limits.tries(TRIES),
                            Limits.services(FIRST_WAIT),
                            Limits.services(LONGEST_WAIT))
                    .pausing(pause)
                    .telling(failed -> tell(ask, failed, pause.nanoTime() - tryStarted[0]))
                    .call(
                            whole,
                            MatrixClient::again,
                            () -> {
                                tryStarted[0] = pause.nanoTime();
                                final Duration left = whole.minusNanos(tryStarted[0] - started);
                                final Wire.Reply reply =
                                        send(
                                                ask.route(),
                                                request(ask, body)
                                                        .timeout(
                                                                left.compareTo(SHORTEST) < 0
                                                                        ? SHORTEST
                                                                        : left),
                                                body);
                                if (reply.statusCode() >= 500) {
                                    throw new Failed(reply, refusal(reply, body));
                                }
                                return reply;
                            });
        } catch (final Failed failed) {
            return failed.reply;
        }
    }

    /** The homeserver's own failure, which another try may get past. */
    private static final class Failed extends Failure {

        private static final long serialVersionUID = 1L;

        private final transient Wire.Reply reply;

        Failed(final Wire.Reply reply, final String refusal) {
            super(Exit.TEMPORARY, refusal);
            this.reply = reply;
        }
    }

    /** A request that ran into its time limit is not asked again, nor is a foreign listener. */
    static Retry.Again again(final Exception failure) {
        if (failure instanceof Failed failed) {
            final Duration wait = failed.reply.retryAfter();
            return wait == null ? Retry.Again.YES : Retry.Again.after(wait);
        }
        return failure.getCause() instanceof IOException cause
                        && !(cause instanceof HttpTimeoutException)
                        && !(cause instanceof SocketWire.ForeignListener)
                ? Retry.Again.YES
                : Retry.Again.NO;
    }

    private void tell(final Ask ask, final Retry.FailedTry failed, final long nanos) {
        FailedTries.tell(
                failedTry(
                                ask,
                                failed.attempt(),
                                nanos,
                                String.valueOf(failed.failure().getMessage()))
                        + "; tried again in "
                        + failed.delay().toMillis()
                        + " ms");
    }

    private String failedTry(final Ask ask, final int attempt, final long nanos, final String why) {
        return ask.route().method()
                + " "
                + Refusal.clean(path(ask), List.of(config.accessToken()))
                + " failed at try "
                + attempt
                + " after "
                + Duration.ofNanos(nanos).toMillis()
                + " ms: "
                + why;
    }

    /** The path without its query, which may hold what no log should. */
    private static String path(final Ask ask) {
        try {
            final String address = ask.address();
            final int query = address.indexOf('?');
            return query < 0 ? address : address.substring(0, query);
        } catch (final Ask.Refused ex) {
            return ask.route().template();
        }
    }

    private HttpRequest.Builder request(final Ask ask, final @Nullable JsonNode body)
            throws Failure {
        final HttpRequest.Builder builder =
                request(ask)
                        .method(
                                ask.route().method(),
                                body == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofByteArray(bytes(body)));
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        return builder;
    }

    JsonNode put(final Ask ask, final JsonNode body) throws Failure {
        return call(ask, "PUT", body);
    }

    JsonNode post(final Ask ask, final JsonNode body) throws Failure {
        return call(ask, "POST", body);
    }

    JsonNode get(final Ask ask) throws Failure {
        return call(ask, "GET", null);
    }

    /**
     * Like {@link #get}, but a 404 - the event or state is not there, or not visible - answers
     * null, and so does an argument no address can hold, which another account may have written.
     */
    @Nullable JsonNode find(final Ask ask) throws Failure {
        try {
            return get(ask);
        } catch (final NotFound | Ask.Refused ex) {
            return null;
        }
    }

    /** Reads whether a write whose answer is not known took effect: what it made, or null. */
    @FunctionalInterface
    interface LookUp<T> {
        @Nullable T find() throws Failure;
    }

    /**
     * Posts what must not be sent twice. When the homeserver failed at it or its answer was lost,
     * {@code lookUp} says whether it took effect, and what it finds is the answer; otherwise the
     * write's own failure is.
     */
    void postOnce(final Ask ask, final JsonNode body, final LookUp<?> lookUp) throws Failure {
        final long started = System.nanoTime();
        try {
            post(ask, body);
        } catch (final Failure failure) {
            found(ask, failure, started, lookUp);
        }
    }

    /** {@link #postOnce} for a write that answers what it made. */
    <T> T makeOnce(final Ask ask, final JsonNode body, final Made<T> made, final LookUp<T> lookUp)
            throws Failure {
        final long started = System.nanoTime();
        final JsonNode answer;
        try {
            answer = post(ask, body);
        } catch (final Failure failure) {
            return found(ask, failure, started, lookUp);
        }
        return made.of(answer);
    }

    /** What a write answered that it made. */
    @FunctionalInterface
    interface Made<T> {
        T of(JsonNode answer) throws Failure;
    }

    <T> T found(final Ask ask, final Failure failure, final long started, final LookUp<T> lookUp)
            throws Failure {
        if (!unsettled(failure)) {
            throw failure;
        }
        final long nanos = System.nanoTime() - started;
        final T found;
        try {
            found = lookUp.find();
        } catch (final Failure unknown) {
            failure.addSuppressed(unknown);
            throw new Unsettled(failure, "looking it up: " + unknown.getMessage());
        }
        if (found == null) {
            throw failure;
        }
        FailedTries.tell(
                failedTry(ask, 1, nanos, String.valueOf(failure.getMessage()))
                        + "; it had taken effect");
        return found;
    }

    /** Whether it is not known if the write took effect: a 5xx, or no answer at all. */
    private static boolean unsettled(final Failure failure) {
        return failure instanceof ServerFailed
                || failure.getCause() instanceof IOException cause
                        && failure.exitCode() == Exit.TEMPORARY
                        && !(cause instanceof SocketWire.ForeignListener);
    }

    /** A write that may have taken effect, and nobody could say. */
    static final class Unsettled extends Failure {

        private static final long serialVersionUID = 1L;

        Unsettled(final Failure write, final String why) {
            super(write.exitCode(), write.getMessage() + "; " + why, write);
        }
    }

    /** A 5xx, told apart from a rate limit, which did nothing. */
    static final class ServerFailed extends Failure {

        private static final long serialVersionUID = 1L;

        ServerFailed(final String reason) {
            super(Exit.TEMPORARY, reason);
        }
    }

    /** A 404, told apart so that {@link #find} can answer it with null. */
    private static final class NotFound extends Failure {

        private static final long serialVersionUID = 1L;

        NotFound(final String reason) {
            super(Exit.PROTOCOL, reason);
        }
    }

    /**
     * One request's limit: its default times {@code services}, never below a held sync, which a
     * small factor would otherwise cut off on every poll.
     */
    static Duration requestTimeout() {
        return PollService.outlastingASync(Limits.services(REQUEST_TIMEOUT));
    }

    static Duration connectTimeout() {
        return Limits.services(CONNECT_TIMEOUT);
    }

    private HttpRequest.Builder request(final Ask ask) throws Failure {
        final HttpRequest.Builder builder =
                HttpRequest.newBuilder(URI.create(endpoint() + ask.address()))
                        .timeout(requestTimeout());
        // Registration and login are made by nobody yet; every other call as the account.
        if (!config.accessToken().isEmpty()) {
            builder.header("Authorization", "Bearer " + config.accessToken());
        }
        return builder;
    }

    private URI endpoint() {
        final URI url = config.homeserver();
        return "unix".equals(url.getScheme()) ? URI.create("http://localhost") : reached(url);
    }

    /**
     * The address asked for {@code url}: a {@code *.localhost} name is this machine, whatever a
     * resolver says.
     */
    static URI reached(final URI url) {
        if (localhostName(url.getHost())) {
            return URI.create(
                    url.getScheme()
                            + "://127.0.0.1"
                            + (url.getPort() < 0 ? "" : ":" + url.getPort())
                            + url.getRawPath());
        }
        return url;
    }

    /** Whether {@code host} is a {@code *.localhost} name, which is asked for at 127.0.0.1. */
    static boolean localhostName(final @Nullable String host) {
        return host != null && host.toLowerCase(Locale.ROOT).endsWith(".localhost");
    }

    private Wire.Reply send(
            final Route route, final HttpRequest.Builder request, final @Nullable JsonNode body)
            throws Failure {
        // Asked at every request: a homeserver that restarted since the last one may have left its
        // port to another account.
        if (!"unix".equals(config.homeserver().getScheme())) {
            Listener.ensureOwn(config.homeserver(), tables, clientPort);
        }
        try {
            return wire.send(route, request);
        } catch (final SocketWire.ForeignListener ex) {
            throw new Failure(
                    Exit.CONFIG,
                    "homeserver "
                            + Config.shown(config.homeserver())
                            + " is not trusted: "
                            + ex.getMessage(),
                    ex);
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.TEMPORARY,
                    "homeserver "
                            + Config.shown(config.homeserver())
                            + " not reachable: "
                            + Refusal.clean(cause(ex), secrets(body)),
                    ex);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Failure(Exit.TEMPORARY, "interrupted while calling the homeserver", ex);
        }
    }

    private JsonNode call(final Ask ask, final String method, final @Nullable JsonNode body)
            throws Failure {
        if (!method.equals(ask.route().method())) {
            throw new IllegalStateException(ask + " is not asked with " + method);
        }
        final HttpRequest.Builder builder = body == null ? request(ask).GET() : request(ask, body);
        final HttpRequest request = builder.build();
        final Wire.Reply response = tried(ask, body);
        final int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return parse(response.body(), request);
        }
        final String reason =
                request.method() + " " + shown(request) + " answered " + refusal(response, body);
        if (status == 401 || status == 403) {
            throw new Failure(Exit.NOT_PERMITTED, reason);
        }
        if (status == 404) {
            throw new NotFound(reason);
        }
        if (status == 413) {
            throw new Failure(Exit.DATA, reason);
        }
        if (status == 429) {
            throw new Failure(Exit.TEMPORARY, reason);
        }
        if (status >= 500) {
            throw new ServerFailed(reason);
        }
        throw new Failure(Exit.PROTOCOL, reason);
    }

    private JsonNode parse(final byte[] body, final HttpRequest request) throws Failure {
        try {
            final JsonNode node = JSON.readTree(body);
            if (node == null || !node.isObject()) {
                throw new Failure(
                        Exit.PROTOCOL,
                        shown(request) + " answered something that is not a JSON object");
            }
            return node;
        } catch (final IOException ex) {
            throw new Failure(
                    Exit.PROTOCOL, shown(request) + " answered something that is not JSON", ex);
        }
    }

    /**
     * Why a connection failed, in words a person can act on. The JDK's connect failures often carry
     * no message of their own, and "ConnectException" alone does not tell a stopped homeserver from
     * a mistyped name.
     */
    static String cause(final Throwable failure) {
        String deepest = null;
        boolean notAccepted = false;
        for (Throwable t = failure; t != null; t = t.getCause()) {
            // The JDK's client reports a refused connection as a ConnectException with no message
            // at all,
            // so "refused" cannot be read - only that nothing accepted the connection.
            notAccepted |= t instanceof ConnectException;
            if (t instanceof UnresolvedAddressException || t instanceof UnknownHostException) {
                return "no such host";
            }
            if (t instanceof HttpConnectTimeoutException) {
                return "timed out connecting";
            }
            if (t instanceof HttpTimeoutException) {
                return "no answer within " + requestTimeout().toSeconds() + " s";
            }
            final String message = t.getMessage();
            if (message != null
                    && message.toLowerCase(Locale.ROOT).contains("connection refused")) {
                return "connection refused";
            }
            if (message != null && !message.isBlank()) {
                deepest = message;
            }
        }
        if (deepest != null) {
            return deepest;
        }
        return notAccepted
                ? "the connection was not accepted (refused, or no route)"
                : failure.getClass().getName();
    }

    private static byte[] bytes(final JsonNode body) {
        try {
            return JSON.writeValueAsBytes(body);
        } catch (final JacksonException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
    }
}
