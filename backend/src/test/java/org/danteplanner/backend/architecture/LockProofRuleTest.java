package org.danteplanner.backend.architecture;

import java.util.HashSet;
import java.util.Optional;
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

    private static final String LOCK_FRAGMENT_SUFFIX = "LocksImpl";

    private static final Set<Class<?>> LOCK_ENTRY_POINTS = Set.of(AccountLocks.class, PlannerLocks.class);

    private static final Set<Class<?>> STATEMENT_EXECUTORS_OTHER_THAN_THE_ENTITY_MANAGER = Set.of(
            JdbcOperations.class, NamedParameterJdbcOperations.class, JdbcClient.class, DataSource.class,
            Connection.class, EntityManagerFactory.class, Repository.class);

    private static final Set<String> PROOFS = Set.of(
            "org.danteplanner.backend.user.api.HeldAccount",
            "org.danteplanner.backend.user.api.OwnedAccount",
            "org.danteplanner.backend.planner.repository.LockedPlanner");

    private static final JavaClasses FIXTURE_CLASSES =
            new ClassFileImporter().importPackages("org.danteplanner.fixture.lockproof");

    static final ArchRule PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_FRAGMENTS =
            classes()
                    .should(callOrReferenceProofFactoriesOnlyFromLockFragments())
                    .as("a static proof factory is called or referenced only by a lock fragment (a non-interface class"
                            + " in a repository package implementing AccountLocks or PlannerLocks) or by a proof type");

    static final ArchRule FRAGMENT_NAMES_AND_ENTRY_POINTS_BELONG_TO_LOCK_FRAGMENTS =
            classes()
                    .should(beALockFragmentWhenNamedOrImplementedLikeOne())
                    .as("a class whose name ends in LocksImpl, and a non-interface class implementing AccountLocks or"
                            + " PlannerLocks, is a lock fragment: a non-interface class in a repository package"
                            + " implementing AccountLocks or PlannerLocks");

    static final ArchRule LOCK_FRAGMENTS_EXECUTE_ONLY_THROUGH_THE_ENTITY_MANAGER =
            classes()
                    .should(dependOnNoOtherStatementExecutorInALockFragment())
                    .as("a lock fragment depends on nothing assignable to JdbcOperations, NamedParameterJdbcOperations,"
                            + " JdbcClient, DataSource, Connection, EntityManagerFactory or a Spring Data repository");

    static final ArchRule LOCK_STATEMENTS_RUN_ONLY_UNDER_THE_LOCK_ORDER =
            classes()
                    .should(reachTheEntityManagerOnlyThroughLockOrder())
                    .as("a lock fragment method that calls the EntityManager also calls LockOrder, itself or through"
                            + " every caller of a private method");

    static final ArchRule NO_FIELD_HOLDS_A_PROOF =
            classes()
                    .should(declareNoProofField())
                    .as("no field's type involves a lock proof, as itself, a type argument or an array component");

    static final ArchRule NO_CONTROLLER_HANDLES_A_PROOF =
            classes()
                    .should(handleNoProofInAController())
                    .as("no controller method's parameter or return type involves a lock proof");

    static final ArchRule NO_TRANSACTIONAL_METHOD_RETURNS_A_PROOF =
            classes()
                    .should(returnNoProofAcrossATransactionBoundary())
                    .as("no non-private @Transactional method's return type involves a lock proof");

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
    void production_WhenScanned_NamesOrImplementsLikeAFragmentOnlyInLockFragments() {
        assertThatCode(() -> FRAGMENT_NAMES_AND_ENTRY_POINTS_BELONG_TO_LOCK_FRAGMENTS.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAClassTakesTheFragmentNameWithoutAnEntryPoint_FailsNamingTheClass() {
        assertThatThrownBy(() -> FRAGMENT_NAMES_AND_ENTRY_POINTS_BELONG_TO_LOCK_FRAGMENTS.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$ForgedLocksImpl is named like a lock fragment or implements an"
                        + " entry point but is not a lock fragment");
    }

    @Test
    void fixture_WhenAnEntryPointIsImplementedOutsideARepositoryPackage_FailsNamingTheClass() {
        assertThatThrownBy(() -> FRAGMENT_NAMES_AND_ENTRY_POINTS_BELONG_TO_LOCK_FRAGMENTS.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$TrustedLocks is named like a lock fragment or implements an"
                        + " entry point but is not a lock fragment")
                .hasMessageNotContaining("LockFragmentFixtures")
                .hasMessageContaining("(2 times)");
    }

    @Test
    void fixture_WhenAClassTakesTheFragmentNameWithoutAnEntryPoint_LosesTheFactoryExemption() {
        assertThatThrownBy(() -> PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_FRAGMENTS.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$ForgedLocksImpl.assume(long)");
    }

    @Test
    void fixture_WhenAnEntryPointIsImplementedOutsideARepositoryPackage_FailsNamingItsFactoryCall() {
        assertThatThrownBy(() -> PROOF_FACTORIES_ARE_CALLED_ONLY_BY_LOCK_FRAGMENTS.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$TrustedLocks.hold(long)");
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

    private static ArchCondition<JavaClass> beALockFragmentWhenNamedOrImplementedLikeOne() {
        return new ArchCondition<>("be a lock fragment when named like one or implementing an entry point") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                boolean looksLikeAFragment = origin.getSimpleName().endsWith(LOCK_FRAGMENT_SUFFIX)
                        || !origin.isInterface() && implementsAnEntryPoint(origin);
                if (looksLikeAFragment && !isLockFragment(origin)) {
                    events.add(SimpleConditionEvent.violated(origin, origin.getName()
                            + " is named like a lock fragment or implements an entry point but is not a lock fragment"));
                }
            }
        };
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
        return !type.isInterface()
                && type.getPackageName().matches(".*\\.repository(\\..*)?")
                && implementsAnEntryPoint(type);
    }

    private static boolean implementsAnEntryPoint(JavaClass type) {
        return LOCK_ENTRY_POINTS.stream().anyMatch(entryPoint -> type.isAssignableTo(entryPoint));
    }

    private static boolean involvesProof(JavaType type) {
        return type.getAllInvolvedRawTypes().stream().anyMatch(LockProofRuleTest::isProof);
    }

    private static boolean isProof(JavaClass type) {
        return PROOFS.contains(type.getName());
    }
}
