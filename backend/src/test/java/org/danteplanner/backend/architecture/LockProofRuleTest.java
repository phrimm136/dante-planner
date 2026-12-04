package org.danteplanner.backend.architecture;

import java.util.Set;

import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RestController;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LockProofRuleTest {

    private static final String FIXTURE = "org.danteplanner.fixture.lockproof.LockProofFixtures";

    private static final Set<String> PROOFS = Set.of(
            "org.danteplanner.backend.user.api.HeldAccount",
            "org.danteplanner.backend.user.api.OwnedAccount",
            "org.danteplanner.backend.planner.repository.LockedPlanner");

    private static final Set<String> LOCK_ADAPTERS = Set.of(
            "org.danteplanner.backend.user.service.AccountLocksAdapter",
            "org.danteplanner.backend.planner.repository.PlannerLocksImpl");

    private static final JavaClasses FIXTURE_CLASSES =
            new ClassFileImporter().importPackages("org.danteplanner.fixture.lockproof");

    static final ArchRule PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_ADAPTERS =
            classes()
                    .should(callProofFactoriesOnlyFromLockAdapters())
                    .as("a lock proof is made only by the adapter that ran its lock statement");

    static final ArchRule NO_FIELD_HOLDS_A_PROOF =
            classes()
                    .should(declareNoProofField())
                    .as("a lock proof lives in a local, never in a field that outlives its transaction");

    static final ArchRule NO_CONTROLLER_HANDLES_A_PROOF =
            classes()
                    .should(handleNoProofInAController())
                    .as("a controller neither takes nor returns a lock proof");

    static final ArchRule NO_PUBLIC_TRANSACTIONAL_METHOD_RETURNS_A_PROOF =
            classes()
                    .should(returnNoProofAcrossATransactionBoundary())
                    .as("a public @Transactional method returns no lock proof, whose lock ends with that transaction");

    @Test
    void production_WhenScanned_CallsProofFactoriesOnlyFromLockAdapters() {
        assertThatCode(() -> PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_ADAPTERS.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAProofIsMadeOutsideALockAdapter_FailsNamingTheCaller() {
        assertThatThrownBy(() -> PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_ADAPTERS.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$ForgedProof.forged()");
    }

    @Test
    void production_WhenScanned_KeepsNoProofInAField() {
        assertThatCode(() -> NO_FIELD_HOLDS_A_PROOF.check(ImportedClasses.production())).doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAFieldHoldsAProof_FailsNamingTheField() {
        assertThatThrownBy(() -> NO_FIELD_HOLDS_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$KeptProof.kept");
    }

    @Test
    void production_WhenScanned_HandlesNoProofInAController() {
        assertThatCode(() -> NO_CONTROLLER_HANDLES_A_PROOF.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAControllerTakesAProof_FailsNamingTheHandler() {
        assertThatThrownBy(() -> NO_CONTROLLER_HANDLES_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$ProofController.handle(");
    }

    @Test
    void production_WhenScanned_ReturnsNoProofFromAPublicTransactionalMethod() {
        assertThatCode(() -> NO_PUBLIC_TRANSACTIONAL_METHOD_RETURNS_A_PROOF.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAPublicTransactionalMethodReturnsAProof_FailsNamingTheMethod() {
        assertThatThrownBy(() -> NO_PUBLIC_TRANSACTIONAL_METHOD_RETURNS_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$TransactionalProofReturner.held(");
    }

    private static ArchCondition<JavaClass> callProofFactoriesOnlyFromLockAdapters() {
        return new ArchCondition<>("call proof factories only from lock adapters") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (LOCK_ADAPTERS.contains(origin.getName()) || isProof(origin)) {
                    return;
                }
                origin.getMethodCallsFromSelf().stream()
                        .filter(call -> isProof(call.getTargetOwner()))
                        .filter(call -> call.getTarget().resolveMember()
                                .map(method -> method.getModifiers().contains(JavaModifier.STATIC)
                                        && isProof(method.getRawReturnType()))
                                .orElse(false))
                        .forEach(call -> events.add(SimpleConditionEvent.violated(call, call.getDescription())));
            }
        };
    }

    private static ArchCondition<JavaClass> declareNoProofField() {
        return new ArchCondition<>("declare no field of a proof type") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                origin.getFields().stream()
                        .filter(field -> isProof(field.getRawType()))
                        .forEach(field -> events.add(SimpleConditionEvent.violated(field,
                                field.getFullName() + " holds " + field.getRawType().getName())));
            }
        };
    }

    private static ArchCondition<JavaClass> handleNoProofInAController() {
        return new ArchCondition<>("take or return no proof in a controller") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (!origin.isAnnotatedWith(RestController.class) && !origin.isAnnotatedWith(Controller.class)) {
                    return;
                }
                origin.getMethods().stream()
                        .filter(method -> isProof(method.getRawReturnType())
                                || method.getRawParameterTypes().stream().anyMatch(LockProofRuleTest::isProof))
                        .forEach(method -> events.add(SimpleConditionEvent.violated(method,
                                method.getFullName() + " handles a lock proof")));
            }
        };
    }

    private static ArchCondition<JavaClass> returnNoProofAcrossATransactionBoundary() {
        return new ArchCondition<>("return no proof from a public @Transactional method") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                origin.getMethods().stream()
                        .filter(method -> method.getModifiers().contains(JavaModifier.PUBLIC))
                        .filter(LockProofRuleTest::isTransactional)
                        .filter(method -> isProof(method.getRawReturnType()))
                        .forEach(method -> events.add(SimpleConditionEvent.violated(method,
                                method.getFullName() + " returns a lock proof across its transaction")));
            }
        };
    }

    private static boolean isTransactional(JavaMethod method) {
        return method.isAnnotatedWith(Transactional.class) || method.getOwner().isAnnotatedWith(Transactional.class);
    }

    private static boolean isProof(JavaClass type) {
        return PROOFS.contains(type.getName());
    }
}
