package org.danteplanner.backend.moderation.repository;

import jakarta.persistence.EntityManager;

import java.util.UUID;

import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.moderation.entity.PlannerReport;

class PlannerReportInsertsImpl implements PlannerReportInserts {

    private final EntityManager entityManager;

    PlannerReportInsertsImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public PlannerReport insert(UnrestrictedMember reporter, UUID plannerId) {
        PlannerReport report = new PlannerReport(reporter.userId(), plannerId);
        entityManager.persist(report);
        return report;
    }
}
