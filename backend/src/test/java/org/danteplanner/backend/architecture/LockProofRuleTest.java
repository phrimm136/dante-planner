package org.danteplanner.backend.architecture;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import jakarta.persistence.EntityManager;

import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RestController;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.lock.LockOrder;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LockProofRuleTest {

    private static final String FIXTURE = "org.danteplanner.fixture.lockproof.LockProofFixtures";

    private static final String LOCK_FRAGMENT_SUFFIX = "LocksImpl";

    private static final Set<String> PROOFS = Set.of(
            "org.danteplanner.backend.user.api.HeldAccount",
            "org.danteplanner.backend.user.api.OwnedAccount",
            "org.danteplanner.backend.planner.repository.LockedPlanner");

    private static final JavaClasses FIXTURE_CLASSES =
            new ClassFileImporter().importPackages("org.danteplanner.fixture.lockproof");

    static final ArchRule PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_FRAGMENTS =
            classes()
                    .should(callOrReferenceProofFactoriesOnlyFromLockFragments())
                    .as("a lock proof is made only by the lock fragment that ran its lock statement");

    static final ArchRule LOCK_STATEMENTS_RUN_ONLY_UNDER_THE_LOCK_ORDER =
            classes()
                    .should(reachTheEntityManagerOnlyThroughLockOrder())
                    .as("a lock fragment reaches its statement only from inside LockOrder.acquire");

    static final ArchRule NO_FIELD_HOLDS_A_PROOF =
            classes()
                    .should(declareNoProofField())
                    .as("a lock proof lives in a local, never in a field that outlives its transaction");

    static final ArchRule NO_CONTROLLER_HANDLES_A_PROOF =
            classes()
                    .should(handleNoProofInAController())
                    .as("a controller neither takes nor returns a lock proof");

    static final ArchRule NO_TRANSACTIONAL_METHOD_RETURNS_A_PROOF =
            classes()
                    .should(returnNoProofAcrossATransactionBoundary())
                    .as("a proxied @Transactional method returns no lock proof, whose lock ends with that transaction");

    @Test
    void production_WhenScanned_MakesProofsOnlyInLockFragments() {
        assertThatCode(() -> PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_FRAGMENTS.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAProofFactoryIsCalledOutsideALockFragment_FailsNamingTheCaller() {
        assertThatThrownBy(() -> PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_FRAGMENTS.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$ForgedProof.forged()");
    }

    @Test
    void fixture_WhenAProofFactoryIsReferencedOutsideALockFragment_FailsNamingTheReference() {
        assertThatThrownBy(() -> PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_FRAGMENTS.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$ReferencedFactory.factory()");
    }

    @Test
    void production_WhenScanned_RunsLockStatementsOnlyUnderTheLockOrder() {
        assertThatCode(() -> LOCK_STATEMENTS_RUN_ONLY_UNDER_THE_LOCK_ORDER.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenALockFragmentReachesItsStatementOutsideTheOrder_FailsNamingOnlyThatMethod() {
        assertThatThrownBy(() -> LOCK_STATEMENTS_RUN_ONLY_UNDER_THE_LOCK_ORDER.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$UnguardedLocksImpl.lock(java.util.UUID)")
                .hasMessageNotContaining("GuardedLocksImpl.statement")
                .hasMessageContaining("(1 times)");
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
    void fixture_WhenAFieldHoldsAProofInsideAGenericType_FailsNamingTheField() {
        assertThatThrownBy(() -> NO_FIELD_HOLDS_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$KeptOptionalProof.kept");
    }

    @Test
    void fixture_WhenAFieldHoldsAnArrayOfProofs_FailsNamingTheField() {
        assertThatThrownBy(() -> NO_FIELD_HOLDS_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$KeptProofArray.kept");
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
    void fixture_WhenAControllerReturnsAProofInsideAGenericType_FailsNamingTheHandler() {
        assertThatThrownBy(() -> NO_CONTROLLER_HANDLES_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$OptionalProofController.handle(");
    }

    @Test
    void production_WhenScanned_ReturnsNoProofFromATransactionalMethod() {
        assertThatCode(() -> NO_TRANSACTIONAL_METHOD_RETURNS_A_PROOF.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAPublicTransactionalMethodReturnsAProof_FailsNamingTheMethod() {
        assertThatThrownBy(() -> NO_TRANSACTIONAL_METHOD_RETURNS_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$TransactionalProofReturner.held(");
    }

    @Test
    void fixture_WhenATransactionalMethodReturnsAProofInsideAGenericType_FailsNamingTheMethod() {
        assertThatThrownBy(() -> NO_TRANSACTIONAL_METHOD_RETURNS_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$TransactionalOptionalProofReturner.held(");
    }

    @Test
    void fixture_WhenAPackagePrivateTransactionalMethodReturnsAProof_FailsNamingTheMethod() {
        assertThatThrownBy(() -> NO_TRANSACTIONAL_METHOD_RETURNS_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$PackagePrivateTransactionalProofReturner.held(");
    }

    private static ArchCondition<JavaClass> callOrReferenceProofFactoriesOnlyFromLockFragments() {
        return new ArchCondition<>("call or reference proof factories only from lock fragments") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (isLockFragment(origin) || isProof(origin)) {
                    return;
                }
                Stream.<JavaAccess<?>>concat(
                                origin.getMethodCallsFromSelf().stream(),
                                origin.getMethodReferencesFromSelf().stream())
                        .filter(access -> isProof(access.getTargetOwner()))
                        .filter(access -> factoryTarget(access).isPresent())
                        .forEach(access -> events.add(SimpleConditionEvent.violated(access, access.getDescription())));
            }
        };
    }

    private static Optional<JavaMethod> factoryTarget(JavaAccess<?> access) {
        return access.getTarget().resolveMember()
                .filter(JavaMethod.class::isInstance)
                .map(JavaMethod.class::cast)
                .filter(method -> method.getModifiers().contains(JavaModifier.STATIC)
                        && isProof(method.getRawReturnType()));
    }

    private static ArchCondition<JavaClass> reachTheEntityManagerOnlyThroughLockOrder() {
        return new ArchCondition<>("reach the entity manager only through LockOrder.acquire") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (!isLockFragment(origin)) {
                    return;
                }
                origin.getCodeUnits().stream()
                        .filter(unit -> callsOwnedBy(unit, EntityManager.class.getName()))
                        .filter(unit -> !guarded(unit, new HashSet<>()))
                        .forEach(unit -> events.add(SimpleConditionEvent.violated(unit,
                                unit.getFullName() + " reaches the entity manager without LockOrder.acquire")));
            }
        };
    }

    private static boolean guarded(JavaCodeUnit unit, Set<JavaCodeUnit> visited) {
        if (callsOwnedBy(unit, LockOrder.class.getName())) {
            return true;
        }
        if (!unit.getModifiers().contains(JavaModifier.PRIVATE) || !visited.add(unit)) {
            return false;
        }
        Set<JavaCodeUnit> callers = new HashSet<>();
        unit.getAccessesToSelf().forEach(access -> callers.add(access.getOrigin()));
        return !callers.isEmpty() && callers.stream().allMatch(caller -> guarded(caller, visited));
    }

    private static boolean callsOwnedBy(JavaCodeUnit unit, String owner) {
        return unit.getCallsFromSelf().stream().anyMatch(call -> call.getTargetOwner().getName().equals(owner));
    }

    private static ArchCondition<JavaClass> declareNoProofField() {
        return new ArchCondition<>("declare no field whose type involves a proof") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                origin.getFields().stream()
                        .filter(field -> involvesProof(field.getType()))
                        .forEach(field -> events.add(SimpleConditionEvent.violated(field,
                                field.getFullName() + " holds " + field.getType().getName())));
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
                        .filter(method -> involvesProof(method.getReturnType())
                                || method.getParameterTypes().stream().anyMatch(LockProofRuleTest::involvesProof))
                        .forEach(method -> events.add(SimpleConditionEvent.violated(method,
                                method.getFullName() + " handles a lock proof")));
            }
        };
    }

    private static ArchCondition<JavaClass> returnNoProofAcrossATransactionBoundary() {
        return new ArchCondition<>("return no proof from a proxied @Transactional method") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                origin.getMethods().stream()
                        .filter(method -> !method.getModifiers().contains(JavaModifier.PRIVATE))
                        .filter(LockProofRuleTest::isTransactional)
                        .filter(method -> involvesProof(method.getReturnType()))
                        .forEach(method -> events.add(SimpleConditionEvent.violated(method,
                                method.getFullName() + " returns a lock proof across its transaction")));
            }
        };
    }

    private static boolean isTransactional(JavaMethod method) {
        return method.isAnnotatedWith(Transactional.class) || method.getOwner().isAnnotatedWith(Transactional.class);
    }

    private static boolean isLockFragment(JavaClass type) {
        return type.getSimpleName().endsWith(LOCK_FRAGMENT_SUFFIX);
    }

    private static boolean involvesProof(JavaType type) {
        return type.getAllInvolvedRawTypes().stream().anyMatch(LockProofRuleTest::isProof);
    }

    private static boolean isProof(JavaClass type) {
        return PROOFS.contains(type.getName());
    }
}
