package org.danteplanner.backend.planner.dto;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.failure.Assignment;
import org.danteplanner.backend.support.UpsertRequests;

import static org.assertj.core.api.Assertions.assertThat;

class UpsertPlannerRequestTest {

    @Test
    void keywordAssignment_WhenTheCallerMutatesItsSetAfterward_KeepsTheAssignedKeywords() {
        Set<String> keywords = new HashSet<>(Set.of("Burst"));
        Assignment<Set<String>> assignment = UpsertRequests.draft().selectedKeywords(keywords).build()
                .keywordAssignment();

        keywords.add("Sinking");

        assertThat(assignment).isEqualTo(new Assignment.Assign<>(Set.of("Burst")));
    }
}
