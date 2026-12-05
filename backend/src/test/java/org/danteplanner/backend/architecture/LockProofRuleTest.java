package org.danteplanner.backend.architecture;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

import java.sql.Connection;
import javax.sql.DataSource;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import org.springframework.data.repository.Repository;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.simple.JdbcClient;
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

import org.danteplanner.backend.planner.repository.PlannerLocks;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.user.api.AccountLocks;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LockProofRuleTest {

    private static final String FIXTURE = "org.danteplanner.fixture.lockproof.LockProofFixtures";

    private static final String FRAGMENT_FIXTURE = "org.danteplanner.fixture.lockproof.repository.LockFragmentFixtures";

    private static final Set<Class<?>> LOCK_ENTRY_POINTS = Set.of(AccountLocks.class, PlannerLocks.class);

    private static final Set<Class<?>> STATEMENT_EXECUTORS_OTHER_THAN_THE_ENTITY_MANAGER = Set.of(
            JdbcOperations.class, NamedParameterJdbcOperations.class, JdbcClient.class, DataSource.class,
            Connection.class, EntityManagerFactory.class, Repository.class);

    private static final Set<String> PROOFS = Set.of(
            "org.danteplanner.backend.user.api.HeldAccount",
            "org.danteplanner.backend.user.api.OwnedAccount",
            "org.danteplanner.backend.user.api.DeactivatedAccount",
            "org.danteplanner.backend.user.api.PurgeableAccount",
            "org.danteplanner.backend.user.api.AnyLifeOutcome",
            "org.danteplanner.backend.user.api.HoldOutcome",
            "org.danteplanner.backend.user.api.OwnOutcome",
            "org.danteplanner.backend.user.api.PurgeableOutcome",
            "org.danteplanner.backend.user.api.ActorAndTarget",
            "org.danteplanner.backend.planner.repository.LockedPlanner",
            "org.danteplanner.backend.planner.repository.LockedPlanners",
            "org.danteplanner.backend.planner.repository.PlannerLockOutcome",
            "org.danteplanner.backend.moderation.api.UnrestrictedMember",
            "org.danteplanner.backend.moderation.api.StaffMember",
            "org.danteplanner.backend.shared.lock.LockOrder$Witness");

    private static final JavaClasses FIXTURE_CLASSES =
            new ClassFileImporter().importPackages("org.danteplanner.fixture.lockproof");

    static final ArchRule LOCK_FRAGMENTS_EXECUTE_ONLY_THROUGH_THE_ENTITY_MANAGER =
            classes()
                    .should(dependOnNoOtherStatementExecutorInALockFragment())
                    .as("a lock fragment (a class implementing AccountLocks or PlannerLocks) depends on nothing"
                            + " assignable to JdbcOperations, NamedParameterJdbcOperations, JdbcClient, DataSource,"
                            + " Connection, EntityManagerFactory or a Spring Data repository");

    static final ArchRule LOCK_STATEMENTS_RUN_ONLY_UNDER_THE_LOCK_ORDER =
            classes()
                    .should(reachTheEntityManagerOnlyThroughLockOrder())
                    .as("a lock fragment method that calls the EntityManager also calls LockOrder, itself or through"
                            + " every caller of a private method");

    static final ArchRule ONLY_LOCK_FRAGMENTS_ENTER_THE_LOCK_ORDER =
            classes()
                    .should(enterTheLockOrderOnlyFromALockFragment())
                    .as("no class but a lock fragment (a class implementing AccountLocks or PlannerLocks) and"
                            + " LockOrder itself calls or references LockOrder.acquire");

    static final ArchRule LOCK_ORDER_ENTRIES_RUN_A_STATEMENT =
            classes()
                    .should(reachTheEntityManagerFromEveryLockOrderEntry())
                    .as("a lock fragment method that calls or references LockOrder.acquire also calls the"
                            + " EntityManager, itself or through the private methods of its class that it calls");

    static final ArchRule NO_FIELD_HOLDS_A_PROOF =
            classes()
                    .should(declareNoProofField())
                    .as("no field outside a proof type has a type involving a lock proof or a lock witness, as"
                            + " itself, a type argument or an array component");

    static final ArchRule NO_CONTROLLER_HANDLES_A_PROOF =
            classes()
                    .should(handleNoProofInAController())
                    .as("no controller method's parameter or return type involves a lock proof or a lock witness");

    static final ArchRule NO_TRANSACTIONAL_METHOD_RETURNS_A_PROOF =
            classes()
                    .should(returnNoProofAcrossATransactionBoundary())
                    .as("no non-private @Transactional method's return type involves a lock proof or a lock witness");

    @Test
    void production_WhenScanned_EntersTheLockOrderOnlyFromLockFragments() {
        assertThatCode(() -> ONLY_LOCK_FRAGMENTS_ENTER_THE_LOCK_ORDER.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAClassOutsideAFragmentCallsAcquire_FailsNamingTheCall() {
        assertThatThrownBy(() -> ONLY_LOCK_FRAGMENTS_ENTER_THE_LOCK_ORDER.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$EntersTheOrder.assume(long)")
                .hasMessageNotContaining("LockFragmentFixtures");
    }

    @Test
    void fixture_WhenAClassOutsideAFragmentReferencesAcquire_FailsNamingTheReference() {
        assertThatThrownBy(() -> ONLY_LOCK_FRAGMENTS_ENTER_THE_LOCK_ORDER.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$ReferencesTheOrder.entry()");
    }

    @Test
    void production_WhenScanned_RunsAStatementInEveryLockOrderEntry() {
        assertThatCode(() -> LOCK_ORDER_ENTRIES_RUN_A_STATEMENT.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAFragmentEntersTheOrderWithoutAStatement_FailsNamingTheMethod() {
        assertThatThrownBy(() -> LOCK_ORDER_ENTRIES_RUN_A_STATEMENT.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FRAGMENT_FIXTURE + "$NoStatementLocksImpl.hold(long)")
                .hasMessageContaining(FRAGMENT_FIXTURE + "$NoStatementLocksImpl.own(long)")
                .hasMessageNotContaining("GuardedLocksImpl");
    }

    @Test
    void fixture_WhenAFragmentEntersTheOrderByReferenceWithoutAStatement_FailsNamingTheMethod() {
        assertThatThrownBy(() -> LOCK_ORDER_ENTRIES_RUN_A_STATEMENT.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FRAGMENT_FIXTURE + "$ReferencedEntryLocksImpl.hold(long)");
    }

    @Test
    void production_WhenScanned_RunsFragmentStatementsOnlyThroughTheEntityManager() {
        assertThatCode(() -> LOCK_FRAGMENTS_EXECUTE_ONLY_THROUGH_THE_ENTITY_MANAGER.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenALockFragmentHoldsAnotherStatementExecutor_FailsNamingTheDependency() {
        assertThatThrownBy(() -> LOCK_FRAGMENTS_EXECUTE_ONLY_THROUGH_THE_ENTITY_MANAGER.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FRAGMENT_FIXTURE + "$JdbcLocksImpl")
                .hasMessageContaining(JdbcOperations.class.getName())
                .hasMessageNotContaining("$UnguardedLocksImpl");
    }

    @Test
    void fixture_WhenAClassOutsideARepositoryHoldsTheEntityManager_FailsNamingTheClass() {
        assertThatThrownBy(() -> LayerBoundaryTest.entity_manager_lives_in_repositories.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$ServiceHoldingTheEntityManager");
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
                .hasMessageContaining(FRAGMENT_FIXTURE + "$UnguardedLocksImpl.lock(java.util.UUID)")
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
    void fixture_WhenAFieldHoldsALockWitness_FailsNamingTheField() {
        assertThatThrownBy(() -> NO_FIELD_HOLDS_A_PROOF.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$KeptWitness.kept");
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

    private static ArchCondition<JavaClass> enterTheLockOrderOnlyFromALockFragment() {
        return new ArchCondition<>("enter the lock order only from a lock fragment") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (isLockFragment(origin) || isWithinLockOrder(origin)) {
                    return;
                }
                Stream.<JavaAccess<?>>concat(
                                origin.getMethodCallsFromSelf().stream(),
                                origin.getMethodReferencesFromSelf().stream())
                        .filter(LockProofRuleTest::entersTheLockOrder)
                        .forEach(access -> events.add(SimpleConditionEvent.violated(access, access.getDescription())));
            }
        };
    }

    private static ArchCondition<JavaClass> reachTheEntityManagerFromEveryLockOrderEntry() {
        return new ArchCondition<>("reach the entity manager from every LockOrder.acquire call") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (!isLockFragment(origin)) {
                    return;
                }
                origin.getCodeUnits().stream()
                        .filter(unit -> Stream.<JavaAccess<?>>concat(
                                        unit.getCallsFromSelf().stream(), unit.getMethodReferencesFromSelf().stream())
                                .anyMatch(LockProofRuleTest::entersTheLockOrder))
                        .filter(unit -> !reachesTheEntityManager(unit, new HashSet<>()))
                        .forEach(unit -> events.add(SimpleConditionEvent.violated(unit,
                                unit.getFullName() + " enters LockOrder.acquire without calling the entity manager")));
            }
        };
    }

    private static boolean reachesTheEntityManager(JavaCodeUnit unit, Set<JavaCodeUnit> visited) {
        if (callsOwnedBy(unit, EntityManager.class.getName())) {
            return true;
        }
        if (!visited.add(unit)) {
            return false;
        }
        return unit.getCallsFromSelf().stream()
                .flatMap(call -> call.getTarget().resolveMember().stream())
                .filter(callee -> callee.getOwner().equals(unit.getOwner())
                        && callee.getModifiers().contains(JavaModifier.PRIVATE))
                .anyMatch(callee -> reachesTheEntityManager(callee, visited));
    }

    private static boolean entersTheLockOrder(JavaAccess<?> access) {
        return access.getTargetOwner().getName().equals(LockOrder.class.getName()) && access.getName().equals("acquire");
    }

    private static boolean isWithinLockOrder(JavaClass type) {
        return type.getName().equals(LockOrder.class.getName())
                || type.getName().startsWith(LockOrder.class.getName() + "$");
    }

    private static boolean callsOwnedBy(JavaCodeUnit unit, String owner) {
        return unit.getCallsFromSelf().stream().anyMatch(call -> call.getTargetOwner().getName().equals(owner));
    }

    private static ArchCondition<JavaClass> declareNoProofField() {
        return new ArchCondition<>("declare no field whose type involves a proof") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (isProof(origin)) {
                    return;
                }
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

    private static ArchCondition<JavaClass> dependOnNoOtherStatementExecutorInALockFragment() {
        return new ArchCondition<>("depend on no statement executor but the EntityManager in a lock fragment") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (!isLockFragment(origin)) {
                    return;
                }
                origin.getDirectDependenciesFromSelf().stream()
                        .filter(dependency -> STATEMENT_EXECUTORS_OTHER_THAN_THE_ENTITY_MANAGER.stream()
                                .anyMatch(executor -> dependency.getTargetClass().isAssignableTo(executor)))
                        .forEach(dependency -> events.add(SimpleConditionEvent.violated(dependency,
                                dependency.getDescription())));
            }
        };
    }

    private static boolean isLockFragment(JavaClass type) {
        return !type.isInterface() && LOCK_ENTRY_POINTS.stream().anyMatch(type::isAssignableTo);
    }

    private static boolean involvesProof(JavaType type) {
        return type.getAllInvolvedRawTypes().stream().anyMatch(LockProofRuleTest::isProof);
    }

    private static boolean isProof(JavaClass type) {
        return PROOFS.contains(type.getName())
                || type.getAllRawInterfaces().stream().anyMatch(inherited -> PROOFS.contains(inherited.getName()));
    }
}
