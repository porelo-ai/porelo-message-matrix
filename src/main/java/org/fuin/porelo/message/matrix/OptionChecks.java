package org.fuin.porelo.message.matrix;

/** The lifecycle verbs' options a verb cannot act without, refused in words before it acts. */
final class OptionChecks {

    private OptionChecks() {}

    /** A person's name for {@code join} and {@code part} on the account's own homeserver. */
    static String localPerson(final String person) throws Failure {
        if (person.startsWith(Administrator.ADMIN)) {
            throw new Failure(
                    Exit.USAGE,
                    "a person's name must not begin with '"
                            + Administrator.ADMIN
                            + "', which the machinery's accounts use");
        }
        return person;
    }
}
