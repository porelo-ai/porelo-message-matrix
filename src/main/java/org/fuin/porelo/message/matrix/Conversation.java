package org.fuin.porelo.message.matrix;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A conversation within a project, such as a plan's: the names its room and its relay go by. {@code
 * +} is in no project's and no conversation's name, so neither id can be read as another pair's.
 */
record Conversation(String project, String name) {

    /** What stands between the project and the conversation; a {@code /} cannot pass the gate. */
    static final char SEPARATOR = '+';

    /** The state event that marks a conversation ended. */
    static final String CLOSED = "org.fuin.porelo.closed";

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,47}");

    private static final String RELAY = "porelo-relay-";

    static boolean named(final String name) {
        return NAME.matcher(name).matches();
    }

    String aliasLocalpart() {
        return "porelo-" + project + SEPARATOR + name;
    }

    String alias(final String server) {
        return "#" + aliasLocalpart() + ":" + server;
    }

    /** The relay's localpart for one login; each login in the conversation has its own. */
    String relay(final String login) {
        return relayPrefix() + login;
    }

    String relayPrefix() {
        return RELAY + project + SEPARATOR + name + ".";
    }

    /** The conversation of {@code project} that {@code alias} names on {@code server}, or null. */
    static @Nullable Conversation read(
            final String project, final String server, final String alias) {
        final String prefix = "#porelo-" + project + SEPARATOR;
        final String suffix = ":" + server;
        if (alias.length() <= prefix.length() + suffix.length()
                || !alias.startsWith(prefix)
                || !alias.endsWith(suffix)) {
            return null;
        }
        final String name = alias.substring(prefix.length(), alias.length() - suffix.length());
        return named(name) ? new Conversation(project, name) : null;
    }

    /** Whether {@code name}, an account's localpart without its login, is a relay's. */
    static boolean relayOfOne(final String name) {
        if (!name.startsWith(RELAY)) {
            return false;
        }
        final int plus = name.indexOf(SEPARATOR);
        return plus > RELAY.length()
                && GateRules.project(name.substring(RELAY.length(), plus))
                && named(name.substring(plus + 1));
    }
}
