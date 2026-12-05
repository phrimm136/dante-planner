package org.danteplanner.backend.architecture;

import java.util.List;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.PlannerKeywordBackfillRepository;
import org.danteplanner.fixture.keywordbackfill.UnprovenBackfillWrites;

import static org.assertj.core.api.Assertions.assertThat;

class KeywordBackfillWriteProofTest {

    @Test
    void keywordBackfillRepository_WhenScanned_TakesAndReadsTheLockedPlannerInEveryWrite() {
        JavaClasses production = ImportedClasses.production();

        assertThat(writesOf(production.get(PlannerKeywordBackfillRepository.class)))
                .as("the repository writes planner_content and planner_catalog, so it cannot pass empty")
                .extracting(JavaMethod::getName)
                .containsExactlyInAnyOrder("refreshContentKeywords", "clearContentKeywords", "refreshCatalogKeywords",
                        "clearCatalogKeywords");
        assertThat(unprovenWrites(production, PlannerKeywordBackfillRepository.class)).isEmpty();
    }

    @Test
    void fixture_WhenAWriteTakesNoLockOrLeavesItUnread_IsNamed() {
        JavaClasses fixture = new ClassFileImporter().importClasses(UnprovenBackfillWrites.class);

        assertThat(unprovenWrites(fixture, UnprovenBackfillWrites.class))
                .containsExactlyInAnyOrder("refreshByBareId", "refreshWithAnUnreadLock");
    }

    static List<String> unprovenWrites(JavaClasses classes, Class<?> repository) {
        return writesOf(classes.get(repository)).stream()
                .filter(write -> write.getRawParameterTypes().stream().noneMatch(KeywordBackfillWriteProofTest::isLock)
                        || write.getMethodCallsFromSelf().stream().noneMatch(call -> isLock(call.getTargetOwner())
                                && call.getName().equals("id")))
                .map(JavaMethod::getName)
                .toList();
    }

    private static List<JavaMethod> writesOf(JavaClass repository) {
        return repository.getMethods().stream()
                .filter(method -> method.getMethodCallsFromSelf().stream()
                        .anyMatch(call -> call.getTargetOwner().isEquivalentTo(JdbcTemplate.class)
                                && call.getName().equals("update")))
                .toList();
    }

    private static boolean isLock(JavaClass type) {
        return type.isEquivalentTo(LockedPlanner.class);
    }
}
