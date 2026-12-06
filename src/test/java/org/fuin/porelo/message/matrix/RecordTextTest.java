package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.constant.ClassDesc;
import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A record's default text shows every component, so one that holds a secret would put it into a
 * failed assertion or a log line. Harm guarded: a registration token, which lets anyone register
 * accounts, or an access token, which acts as its account, shown in a test report or a log.
 */
class RecordTextTest {

    /**
     * The words a text component holding a secret is named by: a reply's body may quote a password
     * a command set.
     */
    private static final Pattern SECRET =
            Pattern.compile("(?i)token|password|secret|passphrase|credential|body");

    @Test
    @DisplayName("Every record holding a secret as text writes its own text")
    void everyRecordHoldingASecretWritesItsOwnText() throws Exception {
        assertThat(
                        recordsHoldingASecret().stream()
                                .filter(type -> !declaresItsOwnText(type))
                                .map(Class::getName)
                                .toList())
                .as("records that would show a secret in their default text")
                .isEmpty();
    }

    /** Harm guarded: a search that finds nothing lets every record through. */
    @Test
    @DisplayName("The search finds a record known to hold a secret")
    void theSearchFindsAKnownRecord() throws Exception {
        assertThat(recordsHoldingASecret())
                .as("the account's session holds its access token")
                .contains(Accounts.Session.class);
    }

    @Test
    @DisplayName("A running homeserver's text says its token is set, never the token")
    void aRunningHomeserversTextHidesItsToken() {
        final String token = "registration-marker-7f3a";

        final String text =
                new LocalHomeserver.Running(URI.create("http://127.0.0.1:8008"), 8008, token)
                        .toString();

        assertThat(text).as("the registration token lets anyone register").doesNotContain(token);
        assertThat(text)
                .as("what the text still tells")
                .contains("http://127.0.0.1:8008", "8008", "registrationToken=set");
    }

    @Test
    @DisplayName("An input's text names its variables, never their values")
    void anInputsTextHidesItsValues() {
        final String token = "access-marker-41d0";

        final String text =
                new Input(
                                java.util.Map.of(Config.ACCESS_TOKEN, token),
                                new java.io.ByteArrayInputStream(new byte[0]))
                        .toString();

        assertThat(text).as("the secrets laid over the environment").doesNotContain(token);
        assertThat(text).as("which variables it holds").contains(Config.ACCESS_TOKEN);
    }

    @Test
    @DisplayName(
            "An admin room reply's text names its events, never the body that may quote a password")
    void anAdminRoomReplysTextHidesItsBody() {
        final String password = "password-marker-55ab";

        final String text =
                new AdminRoom.Reply("$sent", "$answer", "Successfully reset to " + password)
                        .toString();

        assertThat(text).as("a reset password quoted in the reply").doesNotContain(password);
        assertThat(text).as("the events it names").contains("$sent", "$answer");
    }

    @Test
    @DisplayName("A configuration's text shows no user-info or query of its homeserver")
    void aConfigurationsTextHidesTheHomeserversCredentials() {
        final String text =
                new Config(
                                URI.create(
                                        "https://user:pw-marker-77@matrix.example.org:8448/base?access_token=q-marker-12#f"),
                                "",
                                null,
                                true)
                        .toString();

        assertThat(text)
                .as("a URL's user-info and query may carry a credential")
                .doesNotContain("pw-marker-77", "q-marker-12", "user:");
        assertThat(text).as("where it is").contains("https://matrix.example.org:8448/base");
    }

    @Test
    @DisplayName("A configuration on a Unix socket shows the socket's path")
    void aConfigurationOnASocketShowsItsPath() {
        assertThat(new Config(URI.create("unix:/run/user/1000/hs.sock"), "", null, true).toString())
                .as("where it is")
                .contains("homeserver=unix:/run/user/1000/hs.sock");
    }

    @Test
    @DisplayName("A configuration's text never shows its access token")
    void aConfigurationsTextHidesItsToken() {
        final String token = "access-marker-9c2e";

        final String text =
                new Config(URI.create("https://matrix.example.org"), token, null, true).toString();

        assertThat(text).as("the access token acts as the account").doesNotContain(token);
    }

    /** Records of the transport with a component of type String named as a secret. */
    private static List<Class<?>> recordsHoldingASecret() throws Exception {
        final Path root =
                Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        final Path directory = root.resolve(Main.class.getPackageName().replace('.', '/'));
        final List<Class<?>> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (final Path file :
                    files.map(Path::getFileName)
                            .map(Path::toString)
                            .filter(name -> name.endsWith(".class"))
                            .sorted()
                            .map(directory::resolve)
                            .toList()) {
                final String name = file.getFileName().toString();
                final Class<?> type =
                        Class.forName(
                                Main.class.getPackageName()
                                        + "."
                                        + name.substring(0, name.length() - ".class".length()),
                                false,
                                RecordTextTest.class.getClassLoader());
                if (type.isRecord() && holdsASecret(type)) {
                    found.add(type);
                }
            }
        }
        assertThat(found).as("records found in %s", directory).isNotEmpty();
        return found;
    }

    /**
     * A text named as a secret, or a map of texts, which may be an environment with the secrets
     * laid over it.
     */
    private static boolean holdsASecret(final Class<?> type) {
        for (final RecordComponent component : type.getRecordComponents()) {
            if (component.getType() == String.class && SECRET.matcher(component.getName()).find()
                    || component.getType() == char[].class
                    || component
                            .getGenericType()
                            .getTypeName()
                            .equals("java.util.Map<java.lang.String, java.lang.String>")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the record's {@code toString} is written in its source: javac writes one into every
     * record, and the one it makes only calls {@code ObjectMethods}, which shows every component.
     */
    private static boolean declaresItsOwnText(final Class<?> type) {
        try (InputStream in =
                type.getResourceAsStream(
                        type.getName().substring(type.getName().lastIndexOf('.') + 1) + ".class")) {
            assertThat(in).as("the class file of %s", type.getName()).isNotNull();
            final ClassModel model = ClassFile.of().parse(in.readAllBytes());
            final MethodModel text =
                    model.methods().stream()
                            .filter(method -> method.methodName().equalsString("toString"))
                            .filter(
                                    method ->
                                            method.methodTypeSymbol()
                                                    .descriptorString()
                                                    .equals("()Ljava/lang/String;"))
                            .findFirst()
                            .orElseThrow();
            return text.code()
                    .orElseThrow()
                    .elementStream()
                    .noneMatch(
                            element ->
                                    element instanceof InvokeDynamicInstruction call
                                            && call.bootstrapMethod()
                                                    .owner()
                                                    .equals(
                                                            ClassDesc.of(
                                                                    "java.lang.runtime.ObjectMethods")));
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
