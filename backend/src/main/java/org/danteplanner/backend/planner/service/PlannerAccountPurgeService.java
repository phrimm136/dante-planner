package org.danteplanner.backend.planner.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.danteplanner.backend.moderation.api.PlannerReportPurge;
import org.danteplanner.backend.planner.repository.LockedPlanners;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerContentRepository;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerKeywordFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerModerationRepository;
import org.danteplanner.backend.planner.repository.PlannerPublicationRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.repository.PlannerVoteRepository;
import org.danteplanner.backend.user.api.AccountLifecycleParticipant;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * What a permanent account deletion has to do to planner-owned rows.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlannerAccountPurgeService implements AccountLifecycleParticipant {

    private final PlannerRepository plannerRepository;
    private final PlannerContentRepository plannerContentRepository;
    private final PlannerPublicationRepository plannerPublicationRepository;
    private final PlannerModerationRepository plannerModerationRepository;
    private final PlannerStatsRepository plannerStatsRepository;
    private final PlannerCatalogRepository plannerCatalogRepository;
    private final PlannerEntityFilterRepository plannerEntityFilterRepository;
    private final PlannerKeywordFilterRepository plannerKeywordFilterRepository;
    private final PlannerVoteRepository plannerVoteRepository;
    private final PlannerReportPurge plannerReportPurge;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void reassignToSentinel(PurgeableAccount account, Long sentinelId) {
        plannerVoteRepository.deleteVotesCollidingWithSentinel(account, sentinelId);
        plannerVoteRepository.reassignUserVotes(account, sentinelId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteOwnedData(PurgeableAccount account) {
        LockedPlanners<PurgeableAccount> owned = plannerRepository.lockAllOwnedBy(account);
        List<UUID> plannerIds = plannerRepository.findIdsByUserId(account.userId());
        if (!plannerIds.isEmpty()) {
            // Reports first: their no-action FKs would block the cascade the user delete relies on.
            plannerReportPurge.deleteReportsFor(account);
            deleteProjectionsOf(account, owned);
        }
        log.debug("Purged the projections of {} locked planners owned by user {}", owned.planners().size(),
                account.userId());
    }

    private void deleteProjectionsOf(PurgeableAccount account, LockedPlanners<PurgeableAccount> owned) {
        plannerEntityFilterRepository.deleteAllOwnedBy(owned);
        plannerKeywordFilterRepository.deleteAllOwnedBy(owned);
        plannerCatalogRepository.deleteAllOwnedBy(owned);
        plannerStatsRepository.deleteAllOwnedBy(account);
        plannerModerationRepository.deleteAllOwnedBy(owned);
        plannerPublicationRepository.deleteAllOwnedBy(owned);
        plannerContentRepository.deleteAllOwnedBy(owned);
    }
}
