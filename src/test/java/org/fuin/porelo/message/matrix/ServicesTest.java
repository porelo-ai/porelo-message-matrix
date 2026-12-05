package org.fuin.porelo.message.matrix;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.belongToAnyOf;
import static com.tngtech.archunit.lang.conditions.ArchConditions.accessField;
import static com.tngtech.archunit.lang.conditions.ArchConditions.callMethod;
import static com.tngtech.archunit.lang.conditions.ArchConditions.dependOnClassesThat;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    /** The classes of the transport, without its tests. */
    private static final JavaClasses CLASSES =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages(Main.class.getPackageName());

    /** Each way of reaching the process, one condition each, so each is proven to find its hit. */
    private static final List<ArchCondition<JavaClass>> PROCESS =
            List.of(
                    callMethod(System.class, "getenv"),
                    callMethod(System.class, "getenv", String.class),
                    callMethod(System.class, "getProperty", String.class),
                    callMethod(System.class, "getProperty", String.class, String.class),
                    callMethod(System.class, "getProperties"),
                    callMethod(System.class, "exit", int.class),
                    callMethod(System.class, "console"),
                    accessField(System.class, "in"),
                    accessField(System.class, "out"),
                    accessField(System.class, "err"),
                    callMethod(ProcessBuilder.class, "environment"),
                    dependOnClassesThat(belongToAnyOf(Runtime.class)),
                    dependOnClassesThat(belongToAnyOf(PrintStream.class)),
                    dependOnClassesThat(belongToAnyOf(java.io.PrintWriter.class)),
                    dependOnClassesThat(belongToAnyOf(java.io.Console.class)),
                    dependOnClassesThat(belongToAnyOf(java.util.Scanner.class)));

    /**
     * What only an entry point may reach: the process's environment, properties, streams, console
     * and exit, the runtime, and the types that print to or read from a console.
     */
    private static final ArchRule NO_PROCESS = reachesTheProcess(inAService());

    private static ArchRule reachesTheProcess(final DescribedPredicate<JavaClass> which) {
        return noClasses()
                .that(which)
                .should(PROCESS.stream().reduce(ArchCondition::or).orElseThrow());
    }

    /** A class named {@code *Service}, or one nested in it. */
    private static DescribedPredicate<JavaClass> inAService() {
        return DescribedPredicate.describe(
                "in a class named *Service",
                type -> type.getName().replaceFirst("\\$.*", "").endsWith("Service"));
    }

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
    @DisplayName("No service reaches the environment, stdin, stdout, stderr or the process's exit")
    void noServiceReachesTheProcess() {
        NO_PROCESS.check(CLASSES);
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

    /** Harm guarded: a rule that finds nothing because it reads nothing or matches nothing. */
    @Test
    @DisplayName("The checks find the entry point, which reads the process by design")
    void theChecksFindAKnownHit() {
        final JavaClasses hits = new ClassFileImporter().importClasses(ReachesTheProcess.class);
        assertThat(PROCESS)
                .allSatisfy(
                        condition ->
                                assertThatThrownBy(() -> noClasses().should(condition).check(hits))
                                        .as(condition.getDescription())
                                        .isInstanceOf(AssertionError.class));
        assertThatThrownBy(
                        () ->
                                reachesTheProcess(JavaClass.Predicates.belongToAnyOf(Main.class))
                                        .check(CLASSES))
                .isInstanceOf(AssertionError.class);
        assertThat(commandLineMembers(Main.class)).isNotEmpty();
    }

    /** One line for each way of reaching the process; read as bytecode, never run. */
    @SuppressWarnings("unused")
    private static final class ReachesTheProcess {
        Object all(final ProcessBuilder builder, final java.io.InputStream input) {
            return List.of(
                    String.valueOf(System.getenv()),
                    String.valueOf(System.getenv("HOME")),
                    String.valueOf(System.getProperty("user.home")),
                    System.getProperty("user.home", "/"),
                    System.getProperties(),
                    String.valueOf(System.console()),
                    System.in,
                    System.out,
                    System.err,
                    builder.environment(),
                    Runtime.getRuntime(),
                    new java.io.PrintWriter(new java.io.StringWriter()),
                    new java.util.Scanner(input));
        }

        void exit() {
            System.exit(1);
        }

        void print(final PrintStream out, final java.io.Console console) {
            out.println(console.readLine());
        }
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
