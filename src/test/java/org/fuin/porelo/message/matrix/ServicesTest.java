package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A use case lives in a service, which knows nothing of the command line: it reads no environment,
 * stdin or arguments and writes no stdout or stderr. Only an entry point does, so a service is
 * tested without them. Every class named {@code *Service} is held to that.
 */
class ServicesTest {

    private static final Path PACKAGE =
            Path.of("src", "main", "java", "org", "fuin", "porelo", "message", "matrix");

    /** What only an entry point may name: the process's environment, streams and exit. */
    private static final Pattern PROCESS =
            Pattern.compile(
                    "\\bSystem\\s*\\.\\s*(getenv|getProperty|getProperties|in|out|err|exit|console)\\b"
                            + "|\\bRuntime\\s*\\.|\\b(PrintStream|PrintWriter|Console|Scanner)\\b"
                            + "|\\.environment\\(\\s*\\)|/dev/std(in|out|err)\\b|/proc/self/environ\\b"
                            + "|\\bMap<String,\\s*String>\\s+(env|environment)\\b");

    /** One line each pattern above must find. */
    private static final List<String> KNOWN_HITS =
            List.of(
                    "final String home = System.getenv(\"HOME\");",
                    "System.getProperty(\"user.home\")",
                    "System.out.println(line);",
                    "System.err.println(line);",
                    "new String(System.in.readAllBytes())",
                    "System.exit(1);",
                    "Runtime.getRuntime().exec(command);",
                    "final PrintStream out,",
                    "final PrintWriter writer,",
                    "new Scanner(input)",
                    "builder.environment().clear();",
                    "Files.readString(Path.of(\"/dev/stdin\"))",
                    "Files.readString(Path.of(\"/proc/self/environ\"))",
                    "final Map<String, String> env)",
                    "final Map<String,String> environment)");

    /**
     * The only members that may take an output stream: the gate's forward, which copies the
     * homeserver's answer to the caller's socket as it comes.
     */
    private static final java.util.Set<String> SOCKET_WRITERS =
            java.util.Set.of(
                    Main.class.getPackageName() + ".GateService$Backend.forward",
                    Main.class.getPackageName() + ".GateService$Forward.to");

    /** The verbs whose use case has moved into a service, each with its service. */
    private static final List<String> SERVICES =
            List.of(
                    "CheckService",
                    "SettingsService",
                    "SetupService",
                    "EnrollService",
                    "RetireService",
                    "JoinService",
                    "PartService",
                    "MembersService",
                    "ClearService",
                    "RenameService",
                    "ReadService",
                    "ReceiptService",
                    "SendService",
                    "PollService",
                    "RoomService",
                    "GateService",
                    "HomeserverTokenService",
                    "ExpelService",
                    "KeepRoomService",
                    "KeepService");

    @Test
    @DisplayName("Every verb moved so far has its service, and every service is found")
    void everyMovedVerbHasItsService() throws IOException {
        assertThat(services()).containsAll(SERVICES);
    }

    @Test
    @DisplayName("No service names the environment, stdin, stdout, stderr or the process's exit")
    void noServiceNamesTheProcess() throws IOException {
        assertThat(services())
                .allSatisfy(
                        service ->
                                assertThat(processLines(source(service)))
                                        .as("lines of %s naming the process", service)
                                        .isEmpty());
    }

    @Test
    @DisplayName("No service takes or keeps arguments, an environment, a stream or a print stream")
    void noServiceTakesTheCommandLine() throws IOException, ClassNotFoundException {
        for (final String service : services()) {
            assertThat(
                            commandLineMembers(
                                    Class.forName(Main.class.getPackageName() + "." + service)))
                    .as("members of %s taking the command line", service)
                    .isEmpty();
        }
    }

    /** Harm guarded: a pattern that finds nothing lets every service through. */
    @Test
    @DisplayName("Each way a service could reach the process is found in a line that does it")
    void everyPatternFindsItsHit() {
        assertThat(KNOWN_HITS)
                .allSatisfy(line -> assertThat(processLines(line)).as(line).isNotEmpty());
    }

    /** Harm guarded: a check that finds nothing because it reads nothing. */
    @Test
    @DisplayName("The checks find the entry point, which reads the process by design")
    void theChecksFindAKnownHit() throws IOException {
        assertThat(processLines(source("Main"))).isNotEmpty();
        assertThat(commandLineMembers(Main.class)).isNotEmpty();
    }

    private static List<String> services() throws IOException {
        try (Stream<Path> files = Files.list(PACKAGE)) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.endsWith("Service.java"))
                    .map(name -> name.substring(0, name.length() - ".java".length()))
                    .sorted()
                    .toList();
        }
    }

    private static String source(final String type) throws IOException {
        return Files.readString(PACKAGE.resolve(type + ".java"), StandardCharsets.UTF_8);
    }

    private static List<String> processLines(final String source) {
        return source.lines()
                .filter(line -> !line.strip().startsWith("*") && !line.strip().startsWith("//"))
                .filter(line -> PROCESS.matcher(line).find())
                .toList();
    }

    /**
     * Constructors, methods and fields, of the class and its nested ones, whose type is an argument
     * array, a stream of the process, or a map of strings as the environment is.
     */
    private static List<String> commandLineMembers(final Class<?> type) {
        final List<String> found = new ArrayList<>();
        final List<Executable> executables = new ArrayList<>();
        final List<Field> fields = new ArrayList<>();
        for (final Class<?> each : withNested(type)) {
            executables.addAll(List.of(each.getDeclaredConstructors()));
            executables.addAll(List.of(each.getDeclaredMethods()));
            fields.addAll(List.of(each.getDeclaredFields()));
        }
        for (final Executable executable : executables) {
            if (executable.isSynthetic()) {
                continue;
            }
            for (final Type parameter : executable.getGenericParameterTypes()) {
                if (parameter == java.io.OutputStream.class
                        && SOCKET_WRITERS.contains(
                                executable.getDeclaringClass().getName()
                                        + "."
                                        + executable.getName())) {
                    continue;
                }
                if (stream(parameter)
                        || executable instanceof java.lang.reflect.Constructor<?>
                                && environment(parameter)) {
                    found.add(executable + " takes " + parameter.getTypeName());
                }
            }
        }
        for (final Field field : fields) {
            if (stream(field.getGenericType()) || environment(field.getGenericType())) {
                found.add(field + " keeps " + field.getGenericType().getTypeName());
            }
        }
        return found;
    }

    private static List<Class<?>> withNested(final Class<?> type) {
        final List<Class<?>> all = new ArrayList<>(List.of(type));
        for (final Class<?> nested : type.getDeclaredClasses()) {
            all.addAll(withNested(nested));
        }
        return all;
    }

    private static boolean stream(final Type type) {
        return type == String[].class
                || type == PrintStream.class
                || type == java.io.PrintWriter.class
                || type == InputStream.class
                || type == java.io.OutputStream.class
                || type == java.io.Writer.class
                || type == java.io.Reader.class;
    }

    private static boolean environment(final Type type) {
        return type instanceof ParameterizedType parameterized
                && parameterized.getRawType() == Map.class
                && List.of(parameterized.getActualTypeArguments())
                        .equals(List.of(String.class, String.class));
    }
}
