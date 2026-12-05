package org.fuin.porelo.message.matrix;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Filters homeserver diagnostics and progress without disclosing credentials. */
final class LogRedactor {

    private LogRedactor() {}

    private static final Pattern ANSI =
            Pattern.compile(
                    "\u001b(?:\\[[0-?]*["
                            + " -/]*[@-~]|\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|[@-_])");

    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private static final Pattern CREDENTIAL =
            Pattern.compile(
                    "token|password|passwd|secret|authorization|bearer|cookie|session|access_token"
                            + "|api[-_]?key",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern JSON_ESCAPE =
            Pattern.compile("\\\\(?:u[0-9a-fA-F]{4}|[\"\\\\/bfnrt])");

    private static final String ALLOWED_PUNCTUATION = " .,:;()[]{} `'\"_-/!?";

    private static final Pattern TOKEN_RUN = Pattern.compile("[A-Za-z0-9_-]{8,}+");

    private static final int CAUSE_LIMIT = 300;

    private static final String WITHHELD =
            "the homeserver's last error was withheld: it held a secret";

    /** Filters bounded log diagnostics, honoring cancellation of their reader. */
    static String diagnosticLine(final String raw, final List<String> secrets) {
        return diagnosticLine(raw, secrets, true);
    }

    /** Filters progress without confusing an interrupted command with a secret-bearing line. */
    static String progressLine(final String raw, final List<String> secrets) {
        return diagnosticLine(raw, secrets, false);
    }

    private static String diagnosticLine(
            final String raw, final List<String> secrets, final boolean interruptible) {
        final String clean = stripControls(raw);
        if (!safeCause(raw, clean, secrets, interruptible)) {
            return WITHHELD;
        }
        return clean.substring(0, Math.min(CAUSE_LIMIT, clean.length()));
    }

    private static boolean safeCause(
            final String raw,
            final String clean,
            final List<String> secrets,
            final boolean interruptible) {
        if (clean.chars().anyMatch(point -> !allowedCharacter(point))) {
            return false;
        }
        final Matcher runs = TOKEN_RUN.matcher(clean);
        while (runs.find()) {
            final String run = runs.group();
            if (run.chars().anyMatch(point -> point >= '0' && point <= '9')
                    && run.chars()
                            .anyMatch(
                                    point ->
                                            point >= 'A' && point <= 'Z'
                                                    || point >= 'a' && point <= 'z')) {
                return false;
            }
        }
        final Set<String> forms = new LinkedHashSet<>();
        forms.add(raw);
        forms.add(clean);
        try {
            for (int round = 0; round < 6; round++) {
                final int before = forms.size();
                for (final String form : List.copyOf(forms)) {
                    if (interruptible && Thread.currentThread().isInterrupted()
                            || forms.size() > 1024) {
                        return false;
                    }
                    forms.add(stripControls(form));
                    forms.add(WHITESPACE.matcher(form).replaceAll(""));
                    forms.add(URLDecoder.decode(form, StandardCharsets.UTF_8));
                    forms.add(jsonUnescaped(form));
                    forms.add(Normalizer.normalize(form, Normalizer.Form.NFKC));
                }
                for (final String form : forms) {
                    if (CREDENTIAL.matcher(form).find()) {
                        return false;
                    }
                    for (final String secret : secrets) {
                        if (containsSecretWindow(form, secret)) {
                            return false;
                        }
                    }
                }
                if (forms.size() == before) {
                    return true;
                }
            }
        } catch (final IllegalArgumentException ex) {
            // Malformed encodings cannot establish that a message is safe.
            return false;
        }
        // Refuse unresolved compositions rather than trusting a partial decoding.
        return false;
    }

    private static boolean containsSecretWindow(final String form, final String secret) {
        if (secret.isEmpty()) {
            return false;
        }
        final int length = Math.min(8, secret.length());
        for (int start = 0; start <= secret.length() - length; start++) {
            if (form.contains(secret.substring(start, start + length))) {
                return true;
            }
        }
        return false;
    }

    private static boolean allowedCharacter(final int point) {
        return point >= 'A' && point <= 'Z'
                || point >= 'a' && point <= 'z'
                || point >= '0' && point <= '9'
                || ALLOWED_PUNCTUATION.indexOf(point) >= 0;
    }

    private static String jsonUnescaped(final String line) {
        return JSON_ESCAPE
                .matcher(line)
                .replaceAll(
                        escape ->
                                Matcher.quoteReplacement(
                                        switch (escape.group().charAt(1)) {
                                            case 'u' ->
                                                    String.valueOf(
                                                            (char)
                                                                    Integer.parseInt(
                                                                            escape.group()
                                                                                    .substring(2),
                                                                            16));
                                            case 'b' -> "\b";
                                            case 'f' -> "\f";
                                            case 'n' -> "\n";
                                            case 'r' -> "\r";
                                            case 't' -> "\t";
                                            default -> escape.group().substring(1);
                                        }));
    }

    static String stripControls(final String line) {
        return CONTROLS.matcher(ANSI.matcher(line).replaceAll("")).replaceAll("");
    }
}
