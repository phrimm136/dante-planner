package org.danteplanner.backend.moderation.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.moderation.api.PriorReport;
import org.danteplanner.backend.moderation.api.PlannerModerationTarget;
import org.danteplanner.backend.moderation.api.PlannerReports;
import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.moderation.api.VisiblePlanner;
import org.danteplanner.backend.moderation.repository.PlannerReportRepository;
import org.danteplanner.backend.moderation.validation.ReportUniquenessValidator;
import org.danteplanner.backend.moderation.validation.ReportUniquenessValidator.FirstPlannerReport;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.springframework.stereotype.Service;
import org.danteplanner.backend.user.api.AccountLocks;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Service for managing planner reports.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlannerReportService implements PlannerReports {

    private final PlannerReportRepository reportRepository;
    private final PlannerModerationTarget plannerTarget;
    private final ReportUniquenessValidator reportUniquenessValidator;
    private final AccountLocks accountLocks;
    private final RestrictionCheck restrictionCheck;

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void createReport(Long userId, UUID plannerId) {
        UnrestrictedMember reporter = restrictionCheck.clear(accountLocks.hold(userId));
        VisiblePlanner planner = plannerTarget.requirePublished(plannerId);

        FirstPlannerReport first = reportUniquenessValidator.requireFirstPlannerReport(
                priorReportOf(userId, plannerId), planner, userId);

        reportRepository.insert(reporter, first.plannerId());
        FreshnessDeclarations.declare(new FreshnessScope.Planner(plannerId));
        log.info("User {} reported planner {}", userId, plannerId);
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public PriorReport priorReportOf(Long userId, UUID plannerId) {
        return reportRepository.existsByUserIdAndPlannerId(userId, plannerId) ? PriorReport.FILED : PriorReport.NONE;
    }
}
