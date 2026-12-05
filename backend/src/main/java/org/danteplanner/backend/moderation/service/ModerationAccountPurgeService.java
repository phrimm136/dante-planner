package org.danteplanner.backend.moderation.service;

import lombok.RequiredArgsConstructor;

import org.danteplanner.backend.moderation.api.PlannerReportPurge;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.moderation.repository.PlannerCommentReportRepository;
import org.danteplanner.backend.moderation.repository.PlannerReportRepository;
import org.danteplanner.backend.user.api.AccountLifecycleParticipant;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a permanent account deletion has to do to report rows.
 */
@Service
@RequiredArgsConstructor
public class ModerationAccountPurgeService implements AccountLifecycleParticipant, PlannerReportPurge {

    private final PlannerReportRepository plannerReportRepository;
    private final PlannerCommentReportRepository plannerCommentReportRepository;
    private final ModerationActionRepository moderationActionRepository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void reassignToSentinel(PurgeableAccount account, Long sentinelId) {
        moderationActionRepository.reassignActorToSentinel(account, sentinelId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteReportsFor(PurgeableAccount purged) {
        plannerCommentReportRepository.deleteAllOnPlannersOf(purged);
        plannerReportRepository.deleteAllOnPlannersOf(purged);
    }
}
