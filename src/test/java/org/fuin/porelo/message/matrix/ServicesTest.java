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
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A use case lives in a service, which knows nothing of the command line: it reads no environment,
 * stdin or arguments and writes no stdout or stderr. Only an entry point does, so a service is
 * tested without them. Every class named {@code *Service} is held to that, and so is each
 * collaborator the services share.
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

    /** A class named {@code *Service}, a collaborator the services share, or one nested in it. */
    private static DescribedPredicate<JavaClass> inAService() {
        return DescribedPredicate.describe(
                "in a class named *Service or a collaborator of the services",
                type -> {
                    final String top = type.getName().replaceFirst("\\$.*", "");
                    return top.endsWith("Service")
                            || COLLABORATORS.contains(top.substring(top.lastIndexOf('.') + 1));
                });
    }

    /**
     * The only members that may take an output stream: the gate's forward, which copies the
     * homeserver's answer to the caller's socket as it comes.
     */
    private static final Set<String> SOCKET_WRITERS =
            Set.of(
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
                    "ConversationService",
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

    /** What the services share, held to the same rule as a service. */
    private static final List<String> COLLABORATORS =
            List.of(
                    "OwnHomeserver",
                    "ProjectAccounts",
                    "PollPositions",
                    "Place",
                    "OptionChecks",
                    "RoomMembership",
                    "CentralRoomPolicy");

    /**
     * The files of the process a literal could name; ArchUnit keeps no string constants, so the
     * class files are read for them.
     */
    private static final Pattern PROCESS_FILE =
            Pattern.compile("/dev/std(in|out|err)\\b|/proc/self/environ\\b");

    /** The generic signature of a {@code Map<String, String>}, as a class file writes it. */
    private static final String STRING_MAP =
            "Ljava/util/Map<Ljava/lang/String;Ljava/lang/String;>;";

    /** The names the environment map goes by, which only an entry point may hand around. */
    private static final Set<String> ENVIRONMENT_NAMES = Set.of("env", "environment");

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
        for (final String service : held()) {
            assertThat(commandLineMembers(serviceClass(service)))
                    .as("members of %s taking the command line", service)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("No service names stdin, stdout, stderr or the process's environment by a literal")
    void noServiceNamesAProcessFile() throws Exception {
        for (final String service : held()) {
            assertThat(processFiles(serviceClass(service)))
                    .as("literals of %s naming a file of the process", service)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("No method of a service takes the environment map, which only a constructor may")
    void noServiceMethodTakesTheEnvironment() throws Exception {
        for (final String service : held()) {
            assertThat(environmentParameters(serviceClass(service)))
                    .as("methods of %s taking the environment", service)
                    .isEmpty();
        }
    }

    /**
     * The lifecycle verbs' services, each answering a record that only the entry point writes, and
     * the helpers that once built their answers.
     */
    private static final List<String> LIFECYCLE =
            List.of(
                    "Members",
                    "ClearReport",
                    "RoomMembership",
                    "SetupService",
                    "EnrollService",
                    "RetireService",
                    "JoinService",
                    "PartService",
                    "ClearService",
                    "MembersService");

    /**
     * Harm guarded: a lifecycle service that builds the JSON Porelo keeps itself can rename or drop
     * a key the one writer and its tests never see.
     */
    @Test
    @DisplayName(
            "No lifecycle service takes or answers a JSON tree; only the entry point writes one")
    void noLifecycleServiceAnswersAJsonTree() throws ClassNotFoundException {
        assertThat(jsonTreeMembers(AnswersAJsonTree.class))
                .as("the known hit, a method answering a JSON tree")
                .containsExactly("AnswersAJsonTree.answer answers ObjectNode");
        for (final String service : LIFECYCLE) {
            assertThat(jsonTreeMembers(serviceClass(service)))
                    .as("members of %s taking or answering a JSON tree", service)
                    .isEmpty();
        }
    }

    /** One method answering a JSON tree, as the lifecycle services once did; read, never run. */
    @SuppressWarnings("unused")
    private static final class AnswersAJsonTree {
        com.fasterxml.jackson.databind.node.ObjectNode answer() {
            return MatrixClient.JSON.createObjectNode();
        }
    }

    /** Methods, constructors and fields of the class and its nested ones naming a JSON tree. */
    private static List<String> jsonTreeMembers(final Class<?> type) {
        final List<String> found = new ArrayList<>();
        for (final Class<?> each : withNested(type)) {
            final List<Executable> executables = new ArrayList<>();
            executables.addAll(List.of(each.getDeclaredConstructors()));
            executables.addAll(List.of(each.getDeclaredMethods()));
            for (final Executable executable : executables) {
                if (executable.isSynthetic()) {
                    continue;
                }
                if (executable instanceof java.lang.reflect.Method method
                        && jsonTree(method.getReturnType())) {
                    found.add(
                            each.getSimpleName()
                                    + "."
                                    + method.getName()
                                    + " answers "
                                    + method.getReturnType().getSimpleName());
                }
                for (final Class<?> parameter : executable.getParameterTypes()) {
                    if (jsonTree(parameter)) {
                        found.add(
                                each.getSimpleName()
                                        + "."
                                        + executable.getName()
                                        + " takes "
                                        + parameter.getSimpleName());
                    }
                }
            }
            for (final Field field : each.getDeclaredFields()) {
                if (jsonTree(field.getType())) {
                    found.add(
                            each.getSimpleName()
                                    + "."
                                    + field.getName()
                                    + " keeps "
                                    + field.getType().getSimpleName());
                }
            }
        }
        return found;
    }

    private static boolean jsonTree(final Class<?> type) {
        return com.fasterxml.jackson.databind.node.ContainerNode.class.isAssignableFrom(type);
    }

    /** Harm guarded: a class-file check that finds nothing lets every service through. */
    @Test
    @DisplayName("The class-file checks find each hit of a class that names the process")
    void theClassFileChecksFindTheirHits() throws Exception {
        assertThat(processFiles(NamesTheProcess.class))
                .as("the literals naming a file of the process")
                .containsExactlyInAnyOrder("/dev/stdin", "/dev/stderr", "/proc/self/environ");
        assertThat(environmentParameters(NamesTheProcess.class))
                .as("the methods taking the environment map by its name")
                .containsExactlyInAnyOrder(
                        "read(env)", "lambda$reader$0(env)", "Nested.write(environment)");
    }

    /** One hit for each class-file check, and a string map by another name; read, never run. */
    @SuppressWarnings("unused")
    private static final class NamesTheProcess {
        Object files() throws IOException {
            return List.of(
                    Files.readString(Path.of("/dev/stdin")),
                    Path.of("/dev/stderr"),
                    Files.readString(Path.of("/proc/self/environ")));
        }

        String read(final Map<String, String> env) {
            return env.toString();
        }

        String members(final Map<String, String> members) {
            return members.toString();
        }

        @SuppressWarnings("rawtypes")
        String raw(final Map table) {
            return table.toString();
        }

        java.util.function.Function<Map<String, String>, String> reader() {
            return (final Map<String, String> env) -> env.toString();
        }

        interface Lookup {
            String find(Map<String, Object> values);
        }

        private static final class Nested {
            String write(final long position, final Map<String, String> environment) {
                return position + environment.toString();
            }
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

    /**
     * Harm guarded: the homeserver the services take keeps the environment and stderr again, and no
     * check sees it, because none holds the collaborators or none finds what they keep.
     */
    @Test
    @DisplayName("The checks hold the own homeserver and find the one made from the environment")
    void theChecksHoldTheOwnHomeserverAndFindItsImplementation() {
        assertThat(inAService().test(CLASSES.get(OwnHomeserver.class)))
                .as("the own homeserver held to the rule")
                .isTrue();
        assertThatThrownBy(
                        () ->
                                reachesTheProcess(
                                                JavaClass.Predicates.belongToAnyOf(
                                                        EnvironmentHomeserver.class))
                                        .check(CLASSES))
                .as("the rule on the homeserver made from the environment")
                .isInstanceOf(AssertionError.class);
        assertThat(commandLineMembers(EnvironmentHomeserver.class))
                .as("members of the homeserver made from the environment taking the command line")
                .isNotEmpty();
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

    private static Class<?> serviceClass(final String service) throws ClassNotFoundException {
        return Class.forName(Main.class.getPackageName() + "." + service);
    }

    /** The string constants of the class and of every class compiled from inside it. */
    private static List<String> processFiles(final Class<?> type) throws Exception {
        final List<String> found = new ArrayList<>();
        for (final ClassModel model : classFiles(type)) {
            model.constantPool()
                    .forEach(
                            entry -> {
                                if (entry instanceof StringEntry string
                                        && PROCESS_FILE.matcher(string.stringValue()).find()) {
                                    found.add(string.stringValue());
                                }
                            });
        }
        return found;
    }

    /**
     * Methods and lambdas, not constructors, of the class and every class compiled from inside it
     * with a {@code Map<String, String>} parameter named as the environment, as {@code
     * Nested.m(name)}.
     */
    private static List<String> environmentParameters(final Class<?> type) throws Exception {
        final List<String> found = new ArrayList<>();
        for (final ClassModel model : classFiles(type)) {
            final String owner =
                    model.thisClass().asInternalName().equals(internalName(type))
                            ? ""
                            : model.thisClass()
                                            .asInternalName()
                                            .substring(internalName(type).length() + 1)
                                    + ".";
            for (final MethodModel method : model.methods()) {
                if (method.methodName().equalsString(ConstantDescs.INIT_NAME)
                        || method.flags().has(AccessFlag.SYNTHETIC)
                                && !method.methodName().stringValue().startsWith("lambda$")) {
                    continue;
                }
                for (final String name : environmentNames(model, method)) {
                    found.add(owner + method.methodName().stringValue() + "(" + name + ")");
                }
            }
        }
        return found;
    }

    /**
     * The names of the method's string-map parameters that the environment goes by, read from its
     * local variable tables; a method whose names the class file does not keep is refused.
     */
    private static List<String> environmentNames(final ClassModel model, final MethodModel method) {
        final List<ClassDesc> parameters = method.methodTypeSymbol().parameterList();
        if (parameters.stream().noneMatch(parameter -> parameter.equals(ConstantDescs.CD_Map))) {
            return List.of();
        }
        final String where =
                model.thisClass().asInternalName() + "." + method.methodName().stringValue();
        final Optional<CodeAttribute> code = method.findAttribute(Attributes.code());
        if (code.isEmpty()) {
            if (method.findAttribute(Attributes.signature())
                    .map(signature -> signature.signature().stringValue().contains(STRING_MAP))
                    .orElse(false)) {
                throw new AssertionError(
                        where + " takes a string map but has no code, so its names cannot be read");
            }
            return List.of();
        }
        final int first = method.flags().has(AccessFlag.STATIC) ? 0 : 1;
        int slots = 0;
        for (final ClassDesc parameter : parameters) {
            slots +=
                    parameter.equals(ConstantDescs.CD_long)
                                    || parameter.equals(ConstantDescs.CD_double)
                            ? 2
                            : 1;
        }
        final int end = first + slots;
        final var variables =
                code.get()
                        .findAttribute(Attributes.localVariableTable())
                        .orElseThrow(
                                () ->
                                        new AssertionError(
                                                where
                                                        + " keeps no local variables: compile with"
                                                        + " debug information"))
                        .localVariables();
        if (method.methodName().stringValue().startsWith("lambda$")) {
            // javac keeps no generic types for a lambda's parameters, so any map is taken.
            return variables.stream()
                    .filter(variable -> variable.startPc() == 0)
                    .filter(variable -> variable.slot() >= first && variable.slot() < end)
                    .filter(
                            variable ->
                                    variable.type()
                                            .equalsString(ConstantDescs.CD_Map.descriptorString()))
                    .map(variable -> variable.name().stringValue())
                    .filter(ENVIRONMENT_NAMES::contains)
                    .toList();
        }
        // Without generic locals javac writes no type table, and then no parameter is a string map.
        return code
                .get()
                .findAttribute(Attributes.localVariableTypeTable())
                .map(table -> table.localVariableTypes())
                .orElse(List.of())
                .stream()
                .filter(variable -> variable.startPc() == 0)
                .filter(variable -> variable.slot() >= first && variable.slot() < end)
                .filter(variable -> variable.signature().equalsString(STRING_MAP))
                .map(variable -> variable.name().stringValue())
                .filter(ENVIRONMENT_NAMES::contains)
                .toList();
    }

    /**
     * The class file of the type and of every class compiled from inside it, anonymous ones too.
     */
    private static List<ClassModel> classFiles(final Class<?> type) throws Exception {
        final Path directory =
                Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                        .resolve(type.getPackageName().replace('.', '/'));
        final String top = internalName(type).substring(internalName(type).lastIndexOf('/') + 1);
        final List<ClassModel> models = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (final Path file :
                    files.filter(
                                    file -> {
                                        final String name = file.getFileName().toString();
                                        return name.equals(top + ".class")
                                                || (name.startsWith(top + "$")
                                                        && name.endsWith(".class"));
                                    })
                            .sorted()
                            .toList()) {
                models.add(ClassFile.of().parse(file));
            }
        }
        assertThat(models).as("class files of %s", type.getName()).isNotEmpty();
        return models;
    }

    private static String internalName(final Class<?> type) {
        return type.getName().replace('.', '/');
    }

    /** The services and the collaborators they share. */
    private static List<String> held() throws IOException {
        return Stream.concat(services().stream(), COLLABORATORS.stream()).toList();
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
