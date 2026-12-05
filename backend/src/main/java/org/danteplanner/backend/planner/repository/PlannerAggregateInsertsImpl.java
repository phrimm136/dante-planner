package org.danteplanner.backend.planner.repository;

import jakarta.persistence.EntityManager;

import org.danteplanner.backend.planner.entity.PlannerContent;
import org.danteplanner.backend.planner.entity.PlannerModeration;
import org.danteplanner.backend.planner.entity.PlannerPublication;
import org.danteplanner.backend.planner.entity.PlannerStats;

class PlannerAggregateInsertsImpl implements PlannerAggregateInserts {

    private final EntityManager entityManager;

    PlannerAggregateInsertsImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public void insertSatellites(LockedPlanner planner, PlannerContent content) {
        if (!planner.id().equals(content.getPlannerId())) {
            throw new IllegalStateException("content of planner " + content.getPlannerId() + " under " + planner);
        }
        entityManager.persist(content);
        entityManager.persist(PlannerPublication.draft(planner.id()));
        entityManager.persist(PlannerModeration.clear(planner.id()));
        entityManager.persist(PlannerStats.builder().plannerId(planner.id()).build());
    }
}
