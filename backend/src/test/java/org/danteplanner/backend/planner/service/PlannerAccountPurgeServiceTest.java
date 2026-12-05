package org.danteplanner.backend.planner.service;

import org.danteplanner.backend.user.api.PurgeableAccount;

import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerContentRepository;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerKeywordFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerModerationRepository;
import org.danteplanner.backend.planner.repository.PlannerPublicationRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.repository.PlannerVoteRepository;
import org.danteplanner.backend.support.FakeReportPurge;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.Answer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, ProofScope.class})
class PlannerAccountPurgeServiceTest {

    private static final Long USER_ID = 123L;
    private static final Long SENTINEL_ID = 0L;

    @Mock private PlannerRepository plannerRepository;
    @Mock private PlannerContentRepository plannerContentRepository;
    @Mock private PlannerPublicationRepository plannerPublicationRepository;
    @Mock private PlannerModerationRepository plannerModerationRepository;
    @Mock private PlannerStatsRepository plannerStatsRepository;
    @Mock private PlannerCatalogRepository plannerCatalogRepository;
    @Mock private PlannerEntityFilterRepository plannerEntityFilterRepository;
    @Mock private PlannerKeywordFilterRepository plannerKeywordFilterRepository;
    @Mock private PlannerVoteRepository plannerVoteRepository;

    private final List<Object> journal = new ArrayList<>();
    private final FakeReportPurge plannerReportPurge = new FakeReportPurge(journal);

    private PlannerAccountPurgeService purgeService;

    @BeforeEach
    void setUp() {
        purgeService = new PlannerAccountPurgeService(plannerRepository, plannerContentRepository,
                plannerPublicationRepository, plannerModerationRepository, plannerStatsRepository,
                plannerCatalogRepository, plannerEntityFilterRepository, plannerKeywordFilterRepository,
                plannerVoteRepository, plannerReportPurge);
        lenient().when(plannerRepository.lockAllOwnedBy(any(PurgeableAccount.class)))
                .thenAnswer(invocation -> Proofs.lockedPlanners(USER_ID, List.of()));
    }

    @Test
    void reassignToSentinel_WhenSentinelAlreadyVoted_DeletesCollisionsFirst() {
        purgeService.reassignToSentinel(Proofs.purgeableAccount(USER_ID), SENTINEL_ID);

        // Reassigning a vote the sentinel already cast on the same planner would duplicate the
        // composite key, so the collision has to be dropped before the reassignment runs.
        var inOrder = inOrder(plannerVoteRepository);
        inOrder.verify(plannerVoteRepository).deleteVotesCollidingWithSentinel(any(), eq(SENTINEL_ID));
        inOrder.verify(plannerVoteRepository).reassignUserVotes(any(), eq(SENTINEL_ID));
    }

    @Test
    void deleteOwnedData_WhenPlannersOwned_SweepsEveryRowKeyedByPlannerId() {
        List<UUID> plannerIds = List.of(UUID.randomUUID());
        when(plannerRepository.findIdsByUserId(USER_ID)).thenReturn(plannerIds);

        purgeService.deleteOwnedData(Proofs.purgeableAccount(USER_ID));

        // None of these carry an FK to the planner core, so none is removed by the cascade; every
        // one left behind here outlives the planner it describes.
        var inOrder = inOrder(plannerRepository, plannerEntityFilterRepository,
                plannerKeywordFilterRepository, plannerCatalogRepository, plannerStatsRepository,
                plannerModerationRepository, plannerPublicationRepository, plannerContentRepository);
        inOrder.verify(plannerRepository).lockAllOwnedBy(any(PurgeableAccount.class));
        inOrder.verify(plannerEntityFilterRepository).deleteAllOwnedBy(any());
        inOrder.verify(plannerKeywordFilterRepository).deleteAllOwnedBy(any());
        inOrder.verify(plannerCatalogRepository).deleteAllOwnedBy(any());
        inOrder.verify(plannerStatsRepository).deleteAllOwnedBy(any());
        inOrder.verify(plannerModerationRepository).deleteAllOwnedBy(any());
        inOrder.verify(plannerPublicationRepository).deleteAllOwnedBy(any());
        inOrder.verify(plannerContentRepository).deleteAllOwnedBy(any());
    }

    @Test
    void deleteOwnedData_WhenTheOwnerHasPlanners_DeletesReportsBeforeProjections() {
        List<UUID> owned = List.of(UUID.randomUUID());
        when(plannerRepository.findIdsByUserId(USER_ID)).thenReturn(owned);
        doAnswer(invocation -> {
            journal.add("entity filters deleted");
            return 0;
        }).when(plannerEntityFilterRepository).deleteAllOwnedBy(any());
        doAnswer(invocation -> {
            journal.add("content deleted");
            return 0;
        }).when(plannerContentRepository).deleteAllOwnedBy(any());

        purgeService.deleteOwnedData(Proofs.purgeableAccount(USER_ID));

        // Reports hold no-action FKs to the rows the sweep and the cascade remove, so they go first.
        assertThat(journal).containsExactly(
                new FakeReportPurge.DeleteReportsFor(USER_ID), "entity filters deleted", "content deleted");
    }

    @Test
    void deleteOwnedData_WhenTheOwnerHasNoPlanners_DeletesNothing() {
        when(plannerRepository.findIdsByUserId(USER_ID)).thenReturn(List.of());

        purgeService.deleteOwnedData(Proofs.purgeableAccount(USER_ID));

        assertThat(plannerReportPurge.calls()).isEmpty();
        verifyNoInteractions(plannerEntityFilterRepository, plannerContentRepository);
    }

    @Test
    void deleteOwnedData_WhenPlannersAreOwned_DeletesProjectionsWithoutAViewDelete() {
        List<UUID> owned = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(plannerRepository.findIdsByUserId(USER_ID)).thenReturn(owned);
        doAnswer(journals("entity filter")).when(plannerEntityFilterRepository).deleteAllOwnedBy(any());
        doAnswer(journals("keyword filter")).when(plannerKeywordFilterRepository).deleteAllOwnedBy(any());
        doAnswer(journals("catalog")).when(plannerCatalogRepository).deleteAllOwnedBy(any());
        doAnswer(journals("stats")).when(plannerStatsRepository).deleteAllOwnedBy(any());
        doAnswer(journals("moderation")).when(plannerModerationRepository).deleteAllOwnedBy(any());
        doAnswer(journals("publication")).when(plannerPublicationRepository).deleteAllOwnedBy(any());
        doAnswer(journals("content")).when(plannerContentRepository).deleteAllOwnedBy(any());

        purgeService.deleteOwnedData(Proofs.purgeableAccount(USER_ID));

        assertThat(journal).containsExactly(new FakeReportPurge.DeleteReportsFor(USER_ID), "entity filter",
                "keyword filter", "catalog", "stats", "moderation", "publication", "content");
    }

    private Answer<Integer> journals(String entry) {
        return invocation -> {
            journal.add(entry);
            return 0;
        };
    }
}
