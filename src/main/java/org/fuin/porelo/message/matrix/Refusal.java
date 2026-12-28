package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.forge.http.RateLimit;
import org.jspecify.annotations.Nullable;

/**
 * What a homeserver said when it refused, in words fit for a person's terminal and the gate's log:
 * its status, errcode and error and the wait it asks for, with every secret of the call taken out.
 */
final class Refusal {

    private static final int LIMIT = 1000;

    /** More than {@link #LIMIT} characters need, whatever they are. */
    private static final int READ = 8192;

    private static final Pattern UNPRINTABLE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

    private static final Set<String> SECRET_FIELDS = Set.of("password", "token", "access_token");

    private Refusal() {}

    /** The status alone for an answer that succeeded: its body may hold a new token. */
    static String of(final Wire.Reply reply, final List<String> secrets) {
        if (reply.statusCode() / 100 == 2) {
            return String.valueOf(reply.statusCode());
        }
        final JsonNode body = json(reply.body());
        final Duration wait = wait(reply, body);
        return reply.statusCode()
                + " "
                + clean(words(reply.body(), body), secrets)
                + (wait == null ? "" : ", to wait " + seconds(wait) + " s");
    }

    /** One printable line of at most {@value #LIMIT} characters without any of the secrets. */
    static String clean(final String text, final List<String> secrets) {
        String clean = text;
        for (final String form : forms(secrets)) {
            clean = clean.replace(form, "***");
        }
        clean = UNPRINTABLE.matcher(clean).replaceAll(" ").strip();
        return clean.codePointCount(0, clean.length()) <= LIMIT
                ? clean
                : clean.substring(0, clean.offsetByCodePoints(0, LIMIT)) + "...";
    }

    /** The passwords and tokens a request's body carries, at any depth. */
    static List<String> secretsIn(final @Nullable JsonNode body) {
        final List<String> found = new ArrayList<>();
        if (body != null) {
            body.properties()
                    .forEach(
                            field -> {
                                if (SECRET_FIELDS.contains(field.getKey())
                                        && field.getValue().isTextual()) {
                                    found.add(field.getValue().asText());
                                }
                                found.addAll(secretsIn(field.getValue()));
                            });
        }
        return found;
    }

    /** The wait an answer's headers ask for, or null. */
    static @Nullable Duration retryAfter(final HttpHeaders headers) {
        final RateLimit limit = RateLimit.read(headers, Instant.now());
        return limit == null ? null : limit.retryAfter();
    }

    /** The longer of the header's wait and, for a 429, the one Matrix writes into the body. */
    private static @Nullable Duration wait(final Wire.Reply reply, final @Nullable JsonNode body) {
        final Duration header = reply.retryAfter();
        final JsonNode millis =
                reply.statusCode() == 429 && body != null ? body.path("retry_after_ms") : null;
        if (millis == null || !millis.canConvertToLong() || millis.asLong() < 0) {
            return header;
        }
        final Duration own = Duration.ofMillis(millis.asLong());
        return header == null || own.compareTo(header) > 0 ? own : header;
    }

    private static long seconds(final Duration wait) {
        return wait.toSeconds() + (wait.getNano() > 0 ? 1 : 0);
    }

    private static String words(final byte[] bytes, final @Nullable JsonNode body) {
        if (body != null && body.isObject()) {
            final String errcode = body.path("errcode").asText("");
            final String error = body.path("error").asText("");
            if (errcode.isEmpty() && error.isEmpty()) {
                return "(no Matrix error in the answer)";
            }
            return error.isEmpty() ? errcode : errcode + ": " + error;
        }
        return new String(bytes, 0, Math.min(bytes.length, READ), StandardCharsets.UTF_8)
                .lines()
                .filter(line -> !line.isBlank())
                .findFirst()
                .orElse("(an empty answer)");
    }

    /** The errcode of a refusal's body, or nothing where it holds none that can be one. */
    static String errcode(final byte[] bytes) {
        final JsonNode body = json(bytes);
        final String errcode = body == null ? "" : body.path("errcode").asText("");
        return errcode.matches("[A-Z][A-Z0-9_.]{0,99}") ? errcode : "";
    }

    private static @Nullable JsonNode json(final byte[] body) {
        try {
            return MatrixClient.JSON.readTree(body);
        } catch (final IOException ex) {
            return null;
        }
    }

    /** Each secret as it is and as JSON or an address writes it, the longest first. */
    private static List<String> forms(final List<String> secrets) {
        final Set<String> forms = new LinkedHashSet<>();
        for (final String secret : secrets) {
            if (secret.isEmpty()) {
                continue;
            }
            forms.add(secret);
            forms.add(URLEncoder.encode(secret, StandardCharsets.UTF_8));
            forms.add(Ask.segment(secret));
            try {
                final String quoted = MatrixClient.JSON.writeValueAsString(secret);
                forms.add(quoted.substring(1, quoted.length() - 1));
            } catch (final JacksonException ex) {
                throw new IllegalStateException("A text could not be written as JSON", ex);
            }
        }
        return forms.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }
}
