package org.fuin.porelo.message.matrix;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Pure admission and identity decisions for the host's gate. */
final class GateRules {
    private static final Pattern LOGIN = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private static final Pattern TASK = Pattern.compile("[a-z0-9]([a-z0-9._=-]*[a-z0-9_=-])?");
    private static final Pattern PROJECT = Pattern.compile("[a-z0-9][a-z0-9._=-]{0,120}");

    /** A name the transport takes for a task, with the login: far within a user id's 255 bytes. */
    private static final int MAX_LOCALPART = 160;

    /** A conversation's relay with the login, which names a project and a conversation. */
    private static final int MAX_RELAY = 216;

    private GateRules() {}

    static boolean login(final String login) {
        return LOGIN.matcher(login).matches()
                && !login.equals("porelo")
                && !login.startsWith("porelo-");
    }

    static String localpart(final String account) {
        if (account.startsWith("@")) {
            final int colon = account.indexOf(':');
            if (colon < 2
                    || colon == account.length() - 1
                    || account.substring(colon + 1).chars().anyMatch(c -> c <= 32 || c == '@')) {
                return "";
            }
            return account.substring(1, colon);
        }
        return account;
    }

    static boolean belongs(final String account, final String login) {
        if (!login(login)) {
            return false;
        }
        final String local = localpart(account);
        if (local.equals(login)) {
            return true;
        }
        final int dot = local.lastIndexOf('.');
        return dot > 0
                && local.substring(dot + 1).equals(login)
                && (local.length() <= MAX_LOCALPART
                                && TASK.matcher(local.substring(0, dot)).matches()
                        || local.length() <= MAX_RELAY
                                && Conversation.relayOfOne(local.substring(0, dot)));
    }

    static boolean admitted(final String login, final String group, final boolean expelled) {
        if (!login(login) || expelled) {
            return false;
        }
        final List<String[]> entries =
                group.lines()
                        .map(line -> line.split(":", -1))
                        .filter(fields -> fields[0].equals("porelo-people"))
                        .toList();
        if (entries.size() != 1) {
            return false;
        }
        final String[] fields = entries.getFirst();
        return fields.length == 4
                && fields[2].matches("[0-9]+")
                && Arrays.asList(fields[3].split(",", -1)).contains(login);
    }

    static boolean project(final String project) {
        return PROJECT.matcher(project).matches();
    }

    /** A project's alias is the host's helper's to make, as the administrator, never a client's. */
    static boolean aliasAllowed(final String alias) {
        return !alias.startsWith("porelo-");
    }

    /**
     * A target that gets the person's login token: Element Desktop's own callback, which is its
     * page's {@code vector://vector} address under the scheme {@code element}, a page at the
     * forward the request came in on, or a listener on the person's own computer at {@code
     * localhost} or {@code 127.0.0.1} on any port, where Matrix clients such as Nheko and
     * FluffyChat take their sign-in. Any other site may be one a page the person opened named.
     */
    static boolean redirectAllowed(final String url, final String host) {
        try {
            final URI uri = new URI(oneFragment(url));
            // An opaque URI's query is no query to Java, so a login token in it would go unseen.
            if (!uri.isAbsolute()
                    || uri.isOpaque()
                    || url.chars().anyMatch(c -> c <= 32 || c >= 127)
                    || url.toLowerCase(Locale.ROOT).matches(".*%0[ad].*")) {
                return false;
            }
            final String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            final String authority = uri.getRawAuthority();
            final String path = uri.getRawPath();
            // A path beginning "//" is another site to whatever later takes it as a reference.
            final boolean onePath =
                    path.isEmpty() || (path.startsWith("/") && !path.startsWith("//"));
            // The forward speaks plain HTTP: an https page there would be another listener.
            final boolean ownClient =
                    scheme.equals("element")
                            ? "vector".equals(authority) && !path.isEmpty()
                            : scheme.equals("http")
                                    && uri.getHost() != null
                                    && uri.getPort() <= 65535
                                    && (host.equalsIgnoreCase(authority) && hostAllowed(host)
                                            || localListener(uri));
            if (!ownClient || !onePath) {
                return false;
            }
            final String query = uri.getRawQuery();
            return query == null || !GateRequest.query(query).containsKey("loginToken");
        } catch (final URISyntaxException ex) {
            return false;
        } catch (final java.io.IOException ex) {
            return false;
        }
    }

    /**
     * A client's own listener on the person's computer: {@code localhost} or {@code 127.0.0.1}, on
     * a port of its choosing, with no user part that could name another host.
     */
    private static boolean localListener(final URI uri) {
        final String name = uri.getHost();
        return uri.getRawUserInfo() == null
                && uri.getPort() != 0
                && name != null
                && (name.equalsIgnoreCase("localhost") || name.equals("127.0.0.1"));
    }

    /**
     * The address with every {@code #} after the first escaped. Element names a room by its alias
     * behind its page's own {@code #}, as browsers take it; Java's parser refuses a second one.
     */
    private static String oneFragment(final String url) {
        final int fragment = url.indexOf('#') + 1;
        return fragment == 0
                ? url
                : url.substring(0, fragment) + url.substring(fragment).replace("#", "%23");
    }

    /**
     * An {@code Origin} whose page may read the gate's answers: none (a client that is no browser),
     * Element Desktop's, or the page at the forward the request came in on, its {@code host}. A
     * page on another local port or name, such as the forge's web through the same tunnel, could
     * otherwise register a name of the person's and read its token.
     */
    static boolean originAllowed(final String origin, final String host) {
        if (origin.isEmpty() || origin.equals("vector://vector")) {
            return true;
        }
        return hostAllowed(host) && origin.equalsIgnoreCase("http://" + host);
    }

    /**
     * Whether a browser says the person, or a page at the forward itself, started this navigation:
     * no {@code Sec-Fetch-Site} (no browser, or one before that header), {@code none} or {@code
     * same-origin}. A {@code same-site} page may be on another local port.
     */
    static boolean startedHere(final @Nullable String site) {
        return site == null || site.equals("none") || site.equals("same-origin");
    }

    static boolean clientPath(final String path) {
        return (path.startsWith("/_matrix/client/") || path.startsWith("/_matrix/media/"))
                && Arrays.stream(path.split("/", -1))
                        .noneMatch(part -> part.equals(".") || part.equals(".."));
    }

    static boolean loginTokenValid(
            final String owner, final String caller, final Instant expiry, final Instant now) {
        return login(caller) && owner.equals(caller) && now.isBefore(expiry);
    }

    /**
     * A {@code Host} a client of the forwarded socket sends: a loopback address or a {@code
     * *.localhost} name, with or without a port. Any other is a page elsewhere whose name now
     * points at this machine.
     */
    static boolean hostAllowed(final String host) {
        final String name =
                host.toLowerCase(Locale.ROOT)
                        .replaceFirst("^(\\[[^\\]]*\\]|[^:]*)(:[0-9]{1,5})?$", "$1");
        return name.equals("localhost")
                || name.equals("127.0.0.1")
                || name.equals("[::1]")
                || name.endsWith(".localhost") && name.matches("[a-z0-9.-]+");
    }
}
