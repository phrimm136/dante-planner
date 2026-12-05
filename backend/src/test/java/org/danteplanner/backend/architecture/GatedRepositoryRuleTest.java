package org.danteplanner.backend.architecture;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.architecture.UnprovenWrites.GatedMethod;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GatedRepositoryRuleTest {

    private static final String FIXTURE = "org.danteplanner.fixture.gatedrepository.GatedRepositoryFixtures";

    private static final JavaClasses FIXTURE_CLASSES =
            new ClassFileImporter().importPackages("org.danteplanner.fixture.gatedrepository");

    static final ArchRule WRITES_READ_A_PROOF_OR_CARRY_A_DECISION =
            classes()
                    .should(writeOnlyWithAReadProofOrADecision())
                    .as("every write of a repository a lock proof gates takes a proof and reads it (its @Query names"
                            + " #<parameter>. or its body calls the proof), selects its rows by a proof's key in an"
                            + " equality (a fragment's body passes the key into a statement parameter, an entity's"
                            + " constructor, factory, builder or setter, or a comparison with another value whose"
                            + " unequal branch throws), compares no proof by inequality and, on a planner aggregate"
                            + " table, keys by LockedPlanner or LockedPlanners;"
                            + " or it carries @UnlockedByDecision");

    static final ArchRule DECISIONS_GIVE_A_REASON_OFF_THE_PLANNER_AGGREGATE =
            classes()
                    .should(decideOnlyWithAReasonOffThePlannerAggregate())
                    .as("a write unlocked by decision names its reason and writes no table of the planner aggregate,"
                            + " which only the planner's lock writes");

    static final ArchRule GATED_REPOSITORIES_INHERIT_NO_WRITE =
            classes()
                    .should(inheritNoWriteWhenGated())
                    .as("a repository of a table a lock proof gates extends Spring Data's bare Repository and"
                            + " declares what it uses, so no write reaches it from CrudRepository, ListCrudRepository"
                            + " or JpaRepository");

    @Test
    void production_WhenScanned_InheritsNoWriteIntoAGatedRepository() {
        assertThatCode(() -> GATED_REPOSITORIES_INHERIT_NO_WRITE.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAGatedRepositoryExtendsJpaRepository_FailsNamingTheInheritedWrites() {
        assertThatThrownBy(() -> GATED_REPOSITORIES_INHERIT_NO_WRITE.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$CrudGatedRepository.save(java.lang.Object)")
                .hasMessageContaining(FIXTURE + "$CrudGatedRepository.deleteById(java.lang.Object)")
                .hasMessageNotContaining("findById")
                .hasMessageNotContaining("FreeRepository")
                .hasMessageNotContaining("BareGatedRepository");
    }

    @Test
    void production_WhenScanned_ListsEveryGatedRepositoryMethodWithWhetherItModifies() {
        List<GatedMethod> methods = listing(ImportedClasses.production());

        assertThat(methods).extracting(method -> method.repository().getSimpleName()).as(
                        "the gated set is derived from the tables, so it cannot pass by finding nothing")
                .contains("UserRepository", "PlannerRepository", "PlannerContentRepository",
                        "ModerationActionRepository", "PlannerCommentRepository", "PlannerVoteRepository")
                .doesNotContain("UserSettingsRepository", "ViewFlushBatchRepository");
        assertThat(methods).filteredOn(GatedMethod::modifies).isNotEmpty();
        assertThat(methods).filteredOn(method -> !method.modifies()).isNotEmpty();
    }

    @Test
    void fixture_WhenListed_ClassifiesReadsQueriesDefaultsAndFragments() {
        List<String> listing = listing(FIXTURE_CLASSES).stream()
                .filter(method -> method.repository().getSimpleName().equals("BareGatedRepository"))
                .map(GatedMethod::toString)
                .map(line -> line.substring(line.indexOf('$') + 1))
                .toList();

        assertThat(listing).containsExactly(
                "BareGatedRepository.blank(java.lang.Long) modifies",
                "BareGatedRepository.decided(java.lang.Long) modifies",
                "BareGatedRepository.deleteById(java.lang.Long) modifies",
                "BareGatedRepository.excluding(org.danteplanner.backend.user.api.HeldAccount, java.lang.Long)"
                        + " modifies",
                "BareGatedRepository.findById(java.lang.Long) reads",
                "BareGatedRepository.forAnotherRow(org.danteplanner.backend.user.api.HeldAccount, java.lang.Long)"
                        + " modifies",
                "BareGatedRepository.insertAggregate(org.danteplanner.backend.user.api.HeldAccount, "
                        + FIXTURE + "$AggregateRow) modifies",
                "BareGatedRepository.insertAsserted(org.danteplanner.backend.planner.repository.LockedPlanner, "
                        + FIXTURE + "$GatedRow) modifies",
                "BareGatedRepository.insertChecked(org.danteplanner.backend.planner.repository.LockedPlanner, "
                        + FIXTURE + "$GatedRow) modifies",
                "BareGatedRepository.insertLogged(org.danteplanner.backend.planner.repository.LockedPlanner, "
                        + FIXTURE + "$GatedRow) modifies",
                "BareGatedRepository.insertNullChecked(org.danteplanner.backend.planner.repository.LockedPlanner, "
                        + FIXTURE + "$GatedRow) modifies",
                "BareGatedRepository.insertRow(org.danteplanner.backend.planner.repository.LockedPlanner, "
                        + FIXTURE + "$GatedRow) modifies",
                "BareGatedRepository.insertThrowingWhenEqual(org.danteplanner.backend.planner.repository.LockedPlanner, "
                        + FIXTURE + "$GatedRow) modifies",
                "BareGatedRepository.insertUnread(org.danteplanner.backend.planner.repository.LockedPlanner, "
                        + FIXTURE + "$GatedRow) modifies",
                "BareGatedRepository.proven(org.danteplanner.backend.user.api.HeldAccount) modifies",
                "BareGatedRepository.unproven(java.lang.Long) modifies",
                "BareGatedRepository.unread(org.danteplanner.backend.user.api.HeldAccount, java.lang.Long) modifies");
    }

    @Test
    void production_WhenScanned_TakesAndReadsAProofOrCarriesADecisionInEveryWrite() {
        assertThatCode(() -> WRITES_READ_A_PROOF_OR_CARRY_A_DECISION.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenAWriteTakesNoProofOrLeavesItUnread_FailsNamingEachWrite() {
        assertThatThrownBy(() -> WRITES_READ_A_PROOF_OR_CARRY_A_DECISION.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("unproven " + FIXTURE + "$BareGatedRepository.unproven(java.lang.Long)")
                .hasMessageContaining("unproven " + FIXTURE + "$BareGatedRepository.unread(")
                .hasMessageContaining("unproven " + FIXTURE + "$BareGatedRepository.insertUnread(")
                .hasMessageContaining("unproven " + FIXTURE + "$BareGatedRepository.deleteById(java.lang.Long)")
                .hasMessageNotContaining("BareGatedRepository.proven(")
                .hasMessageNotContaining("BareGatedRepository.insertRow(")
                .hasMessageNotContaining("BareGatedRepository.decided(")
                .hasMessageNotContaining("BareGatedRepository.blank(")
                .hasMessageNotContaining("findById");
    }

    @Test
    void fixture_WhenAWriteComparesItsProofByInequality_FailsNamingTheWrite() {
        assertThatThrownBy(() -> WRITES_READ_A_PROOF_OR_CARRY_A_DECISION.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("excluding by its proof " + FIXTURE + "$BareGatedRepository.excluding(");
    }

    @Test
    void fixture_WhenAWriteSelectsItsRowWithoutItsProof_FailsNamingTheWrite() {
        assertThatThrownBy(() -> WRITES_READ_A_PROOF_OR_CARRY_A_DECISION.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("selecting without its proof " + FIXTURE + "$BareGatedRepository.forAnotherRow(")
                .hasMessageNotContaining("selecting without its proof " + FIXTURE + "$BareGatedRepository.proven(");
    }

    @Test
    void fixture_WhenAFragmentReadsItsProofOnlyIntoALog_FailsNamingTheWrite() {
        assertThatThrownBy(() -> WRITES_READ_A_PROOF_OR_CARRY_A_DECISION.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("writing without its proof's key " + FIXTURE
                        + "$BareGatedRepository.insertLogged(")
                .hasMessageNotContaining("BareGatedRepository.insertChecked(")
                .hasMessageNotContaining("BareGatedRepository.insertRow(");
    }

    @Test
    void fixture_WhenAFragmentChecksItsProofWithoutComparingItOrThrowsOnlyWhenEqual_FailsNamingEachWrite() {
        assertThatThrownBy(() -> WRITES_READ_A_PROOF_OR_CARRY_A_DECISION.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("writing without its proof's key " + FIXTURE
                        + "$BareGatedRepository.insertAsserted(")
                .hasMessageContaining("writing without its proof's key " + FIXTURE
                        + "$BareGatedRepository.insertNullChecked(")
                .hasMessageContaining("writing without its proof's key " + FIXTURE
                        + "$BareGatedRepository.insertThrowingWhenEqual(");
    }

    @Test
    void fixture_WhenAPlannerAggregateWriteTakesOnlyAnAccountProof_FailsNamingTheWrite() {
        assertThatThrownBy(() -> WRITES_READ_A_PROOF_OR_CARRY_A_DECISION.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("aggregate without a planner proof " + FIXTURE
                        + "$AggregateRepository.deleteAllOwnedBy(")
                .hasMessageContaining("aggregate without a planner proof " + FIXTURE
                        + "$BareGatedRepository.insertAggregate(")
                .hasMessageNotContaining("aggregate without a planner proof " + FIXTURE
                        + "$BareGatedRepository.insertRow(");
    }

    @Test
    void production_WhenScanned_GivesEveryDecisionAReasonOffThePlannerAggregate() {
        assertThatCode(() -> DECISIONS_GIVE_A_REASON_OFF_THE_PLANNER_AGGREGATE.check(ImportedClasses.production()))
                .doesNotThrowAnyException();
    }

    @Test
    void fixture_WhenADecisionHasABlankReasonOrWritesThePlannerAggregate_FailsNamingTheWrite() {
        assertThatThrownBy(() -> DECISIONS_GIVE_A_REASON_OFF_THE_PLANNER_AGGREGATE.check(FIXTURE_CLASSES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE + "$BareGatedRepository.blank(java.lang.Long)"
                        + " is unlocked by decision without a reason")
                .hasMessageContaining(FIXTURE + "$AggregateRepository.decided(java.lang.Long)"
                        + " writes a planner aggregate table without its lock")
                .hasMessageNotContaining("BareGatedRepository.decided(");
    }

    private static List<GatedMethod> listing(JavaClasses classes) {
        Collection<JavaClass> all = UnprovenWrites.collected(classes);
        return UnprovenWrites.gatedRepositories(all).stream()
                .flatMap(repository -> UnprovenWrites.methodsOf(repository, all).stream())
                .toList();
    }

    private static ArchCondition<JavaClass> inheritNoWriteWhenGated() {
        return new ArchCondition<>("inherit no write when gated") {

            private Collection<JavaClass> all = List.of();

            @Override
            public void init(Collection<JavaClass> allObjectsToTest) {
                all = allObjectsToTest;
            }

            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (!UnprovenWrites.gatedRepositories(List.of(origin)).isEmpty()) {
                    UnprovenWrites.methodsOf(origin.reflect(), all).stream()
                            .filter(GatedMethod::inherited)
                            .filter(GatedMethod::modifies)
                            .forEach(write -> events.add(SimpleConditionEvent.violated(origin,
                                    write.key() + " is a write inherited from " + write.method().getDeclaringClass()
                                            .getName())));
                }
            }
        };
    }

    private static ArchCondition<JavaClass> decideOnlyWithAReasonOffThePlannerAggregate() {
        return new ArchCondition<>("decide only with a reason, off the planner aggregate") {

            private Collection<JavaClass> all = List.of();

            @Override
            public void init(Collection<JavaClass> allObjectsToTest) {
                all = allObjectsToTest;
            }

            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                UnprovenWrites.gatedRepositories(List.of(origin)).forEach(repository ->
                        UnprovenWrites.misplacedDecisions(repository, all)
                                .forEach(misplaced -> events.add(SimpleConditionEvent.violated(origin, misplaced))));
            }
        };
    }

    private static ArchCondition<JavaClass> writeOnlyWithAReadProofOrADecision() {
        return new ArchCondition<>("write only with a read proof or a decision") {

            private final Map<String, String> found = new LinkedHashMap<>();

            private Collection<JavaClass> all = List.of();

            @Override
            public void init(Collection<JavaClass> allObjectsToTest) {
                all = allObjectsToTest;
                found.putAll(UnprovenWrites.unproven(allObjectsToTest));
            }

            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                if (UnprovenWrites.gatedRepositories(List.of(origin)).isEmpty()) {
                    return;
                }
                UnprovenWrites.methodsOf(origin.reflect(), all).stream()
                        .map(GatedMethod::key)
                        .filter(found::containsKey)
                        .forEach(key -> events.add(SimpleConditionEvent.violated(origin, found.get(key) + " " + key)));
            }
        };
    }
}
