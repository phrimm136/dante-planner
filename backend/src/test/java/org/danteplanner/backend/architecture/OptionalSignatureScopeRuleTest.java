package org.danteplanner.backend.architecture;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import org.danteplanner.backend.shared.failure.Option;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OptionalSignatureScopeRuleTest {

    private static final String PROJECT = "org.danteplanner";
    private static final String ROOT = PROJECT + ".backend";
    private static final Set<String> MODULES =
            Set.of("user", "auth", "moderation", "notification", "admin", "comment", "planner", "shared");
    private static final String CONVERTER_METHOD = "from";
    private static final String FIXTURE_ROOT = "org.danteplanner.fixture.optionalsignature";
    private static final String FIXTURE = FIXTURE_ROOT + ".scoped.OptionalSignatureFixture";

    @Test
    void production_WhenScanned_KeepsOptionalOutOfTheScopedModulesSignatures() {
        assertThatCode(() -> optionalSignaturesAreAbsent(ROOT, MODULES, Option.class.getName())
                .check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAScopedSignatureCarriesOptional_FailsNamingEachSite() {
        assertThatThrownBy(() -> optionalSignaturesAreAbsent(FIXTURE_ROOT, Set.of("scoped"), Option.class.getName())
                .check(new ClassFileImporter().importPackages(FIXTURE_ROOT)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + ".returned() returns java.util.Optional")
                .hasMessageContaining(FIXTURE + ".taken(java.util.Optional) takes java.util.Optional")
                .hasMessageContaining(FIXTURE + ".nested() returns java.util.Optional")
                .hasMessageContaining(FIXTURE + ".held holds java.util.Optional")
                .hasMessageContaining(FIXTURE + ".<init>(java.util.Optional) takes java.util.Optional")
                .hasMessageNotContaining("OptionalSignatureFixtureRepository")
                .hasMessageNotContaining("OutOfScope")
                .hasMessageNotContaining("lambda$")
                .hasMessageContaining("(5 times)");
    }

    @Test
    void fixture_WhenAMethodOverridesALibraryMethodDeclaringOptional_ExemptsOnlyThatOverride() {
        String library = FIXTURE_ROOT + ".library.";
        assertThatThrownBy(() -> optionalSignaturesAreAbsent(FIXTURE_ROOT, Set.of("library"), Option.class.getName())
                .check(new ClassFileImporter().importPackages(FIXTURE_ROOT)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(library + "BucketStore.getProxyConfiguration(java.lang.String) returns java.util.Optional")
                .hasMessageContaining(library + "OptionalMapper.apply(java.lang.String) returns java.util.Optional")
                .hasMessageNotContaining("getProxyConfiguration([B)")
                .hasMessageNotContaining("getCurrentAuditor")
                .hasMessageContaining("(2 times)");
    }

    @Test
    void fixture_WhenAClassTakesOptional_ExemptsOnlyTheConvertersFromMethod() {
        String converter = FIXTURE_ROOT + ".converter.";
        assertThatThrownBy(() -> optionalSignaturesAreAbsent(FIXTURE_ROOT, Set.of("converter"),
                converter + "Converter").check(new ClassFileImporter().importPackages(FIXTURE_ROOT)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(converter + "Converter.to(java.util.Optional) takes java.util.Optional")
                .hasMessageContaining(converter + "Converter.from(java.util.Optional, java.lang.String) takes java.util.Optional")
                .hasMessageContaining(converter + "Stranger.from(java.util.Optional) takes java.util.Optional")
                .hasMessageNotContaining(converter + "Converter.from(java.util.Optional) takes")
                .hasMessageContaining("(3 times)");
    }

    private static ArchRule optionalSignaturesAreAbsent(String root, Set<String> modules, String converter) {
        return classes()
                .that(inScope(root, modules))
                .should(carryNoOptionalInASignatureOrField(converter))
                .allowEmptyShould(true)
                .as(("in the modules %s, no method returns or takes java.util.Optional and no field holds one, "
                        + "inside a generic too; a repository hands its Optional over and the line receiving it "
                        + "turns it into a type; an override of a library method declaring Optional and %s.from(Optional) "
                        + "are the library's contract").formatted(modules, converter));
    }

    private static DescribedPredicate<JavaClass> inScope(String root, Set<String> modules) {
        return describe("are in a scoped module outside its repositories", type -> {
            String name = type.getPackageName();
            return modules.stream().anyMatch(module -> name.equals(root + "." + module)
                            || name.startsWith(root + "." + module + "."))
                    && !Arrays.asList(name.split("\\.")).contains("repository");
        });
    }

    private static ArchCondition<JavaClass> carryNoOptionalInASignatureOrField(String converter) {
        return new ArchCondition<>("carry no Optional in a signature or field") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                for (JavaCodeUnit unit : type.getCodeUnits()) {
                    if (unit.getModifiers().contains(JavaModifier.SYNTHETIC) || isConverter(unit, converter)
                            || unit instanceof JavaMethod method && overridesALibraryOptional(method)) {
                        continue;
                    }
                    if (unit instanceof JavaMethod method && involvesOptional(method.getReturnType())) {
                        events.add(SimpleConditionEvent.violated(method,
                                method.getFullName() + " returns " + Optional.class.getName()));
                    }
                    if (unit.getParameterTypes().stream().anyMatch(OptionalSignatureScopeRuleTest::involvesOptional)) {
                        events.add(SimpleConditionEvent.violated(unit,
                                unit.getFullName() + " takes " + Optional.class.getName()));
                    }
                }
                for (JavaField field : type.getFields()) {
                    if (!field.getModifiers().contains(JavaModifier.SYNTHETIC) && involvesOptional(field.getType())) {
                        events.add(SimpleConditionEvent.violated(field,
                                field.getFullName() + " holds " + Optional.class.getName()));
                    }
                }
            }
        };
    }

    private static boolean isConverter(JavaCodeUnit unit, String converter) {
        return unit.getOwner().getName().equals(converter) && unit.getName().equals(CONVERTER_METHOD)
                && erasure(unit).equals(List.of(Optional.class.getName()));
    }

    private static boolean overridesALibraryOptional(JavaMethod method) {
        JavaClass owner = method.getOwner();
        return Stream.concat(owner.getAllRawSuperclasses().stream(), owner.getAllRawInterfaces().stream())
                .filter(supertype -> !supertype.getPackageName().startsWith(PROJECT))
                .flatMap(supertype -> supertype.getMethods().stream())
                .filter(library -> library.getName().equals(method.getName()) && declaresOptional(library))
                .anyMatch(library -> erasure(library).equals(erasure(method)) || bridgesTo(library, method));
    }

    private static boolean declaresOptional(JavaMethod library) {
        return involvesOptional(library.getReturnType())
                || library.getParameterTypes().stream().anyMatch(OptionalSignatureScopeRuleTest::involvesOptional);
    }

    private static boolean bridgesTo(JavaMethod library, JavaMethod method) {
        return method.getOwner().getMethods().stream()
                .filter(bridge -> bridge.getModifiers().contains(JavaModifier.BRIDGE))
                .filter(bridge -> bridge.getName().equals(library.getName()) && erasure(bridge).equals(erasure(library)))
                .flatMap(bridge -> bridge.getMethodCallsFromSelf().stream())
                .anyMatch(call -> call.getTargetOwner().equals(method.getOwner())
                        && call.getName().equals(method.getName())
                        && call.getTarget().getRawParameterTypes().stream().map(JavaClass::getName).toList()
                                .equals(erasure(method)));
    }

    private static List<String> erasure(JavaCodeUnit unit) {
        return unit.getRawParameterTypes().stream().map(JavaClass::getName).toList();
    }

    private static boolean involvesOptional(JavaType type) {
        return Stream.of(type).flatMap(involved -> involved.getAllInvolvedRawTypes().stream())
                .anyMatch(raw -> raw.isEquivalentTo(Optional.class));
    }
}
