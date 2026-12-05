package org.danteplanner.backend.moderation.repository;

import jakarta.persistence.EntityManager;

import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.moderation.entity.PlannerCommentReport;

class PlannerCommentReportInsertsImpl implements PlannerCommentReportInserts {

    private final EntityManager entityManager;

    PlannerCommentReportInsertsImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public PlannerCommentReport insert(UnrestrictedMember reporter, Long commentId, String reason) {
        PlannerCommentReport report = new PlannerCommentReport(commentId, reporter.userId(), reason);
        entityManager.persist(report);
        return report;
    }
}
