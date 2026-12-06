package org.fuin.porelo.message.matrix;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What Porelo kept from an earlier {@code setup} or {@code enroll} and hands a lifecycle verb among
 * its secrets: each value as it came, absent as null and blank as blank, since the verbs tell the
 * two apart. Its text never shows a secret, nor the homeserver, whose URL may carry one.
 */
record Held(
        @Nullable String homeserver,
        @Nullable String adminToken,
        @Nullable String accessToken,
        @Nullable String registrationToken,
        @Nullable String machineSecret,
        @Nullable String login) {

    /** What the environment, overlaid with the secrets on stdin, holds. */
    static Held from(final Map<String, String> env) {
        return new Held(
                env.get(Config.HOMESERVER),
                env.get(Config.ADMIN_TOKEN),
                env.get(Config.ACCESS_TOKEN),
                env.get(Config.REGISTRATION_TOKEN),
                env.get(Config.MACHINE_SECRET),
                env.get(Config.LOGIN));
    }

    /** The value kept under {@code key}, one of {@link Config}'s names, or null. */
    @Nullable String get(final String key) {
        return switch (key) {
            case Config.HOMESERVER -> homeserver;
            case Config.ADMIN_TOKEN -> adminToken;
            case Config.ACCESS_TOKEN -> accessToken;
            case Config.REGISTRATION_TOKEN -> registrationToken;
            case Config.MACHINE_SECRET -> machineSecret;
            case Config.LOGIN -> login;
            default -> throw new IllegalArgumentException("nothing is kept under " + key);
        };
    }

    /** The value kept under {@code key}; refused when it is absent or blank, saying {@code why}. */
    String required(final String key, final String why) throws Failure {
        final String value = get(key);
        if (value == null || value.isBlank()) {
            throw new Failure(Exit.CONFIG, key + " is not set: " + why);
        }
        return value;
    }

    @Override
    public String toString() {
        return "Held[homeserver="
                + shown(homeserver)
                + ", adminToken="
                + shown(adminToken)
                + ", accessToken="
                + shown(accessToken)
                + ", registrationToken="
                + shown(registrationToken)
                + ", machineSecret="
                + shown(machineSecret)
                + ", login="
                + login
                + "]";
    }

    private static String shown(final @Nullable String secret) {
        return secret == null ? "absent" : secret.isBlank() ? "blank" : "set";
    }
}
