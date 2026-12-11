package org.fuin.porelo.message.matrix;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Map;

/**
 * The account's own homeserver as the entry point finds it from the account's environment. Its
 * progress goes to the caller's stderr, the secrets of the whole environment hidden there.
 */
final class EnvironmentHomeserver implements OwnHomeserver {

    private final Map<String, String> env;

    private final Unit unit;

    private final PrintStream err;

    EnvironmentHomeserver(final Map<String, String> env, final Unit unit, final PrintStream err) {
        this.env = Map.copyOf(env);
        this.unit = unit;
        this.err = err;
    }

    @Override
    public LocalHomeserver.Running ensure() throws Failure {
        return LocalHomeserver.ensure(env, unit, err);
    }

    @Override
    public String registrationToken() throws Failure {
        return HomeserverToken.registrationToken(env);
    }

    @Override
    public ClearReport clear() throws Failure {
        return HomeserverClear.clear(env);
    }

    @Override
    public Administrator.Retake retaking(final MatrixClient nobody) {
        return Keep.retaking(nobody, env, unit, err);
    }

    @Override
    public Path stateDirectory() throws Failure {
        return StateDirectory.of(env);
    }
}
