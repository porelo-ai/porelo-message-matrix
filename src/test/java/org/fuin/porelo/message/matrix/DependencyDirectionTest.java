package org.fuin.porelo.message.matrix;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.belongToAnyOf;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Classes that work together depend on each other one way only, so each can be read and changed
 * without the one that uses it.
 */
class DependencyDirectionTest {

    private static final JavaClasses CLASSES =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages(Main.class.getPackageName());

    @Test
    @DisplayName("The readiness probe uses nothing of the local homeserver that waits on it")
    void readinessProbeKnowsNoLocalHomeserver() {
        noClasses()
                .that(belongToAnyOf(ReadinessProbe.class))
                .should()
                .dependOnClassesThat(belongToAnyOf(LocalHomeserver.class))
                .check(CLASSES);
    }

    @Test
    @DisplayName("Room membership and the place the verbs act on use nothing of the accounts made")
    void membershipAndPlaceKnowNoProjectAccounts() {
        noClasses()
                .that(belongToAnyOf(RoomMembership.class, Place.class))
                .should()
                .dependOnClassesThat(belongToAnyOf(ProjectAccounts.class))
                .check(CLASSES);
    }
}
