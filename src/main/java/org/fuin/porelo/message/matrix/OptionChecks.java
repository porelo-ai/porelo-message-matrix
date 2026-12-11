package org.fuin.porelo.message.matrix;

/** The lifecycle verbs' options a verb cannot act without, refused in words before it acts. */
final class OptionChecks {

    private OptionChecks() {}

    /** A person's name for {@code join} and {@code part}, only on the account's own homeserver. */
    static String localPerson(final String person, final Settings settings) throws Failure {
        if (person.startsWith(Administrator.ADMIN)) {
            throw new Failure(
                    Exit.USAGE,
                    "a person's name must not begin with '"
                            + Administrator.ADMIN
                            + "', which the machinery's accounts use");
        }
        if (settings.homeserver() != null) {
            throw new Failure(Exit.NOT_PERMITTED, "people are managed at the homeserver itself");
        }
        return person;
    }
}
