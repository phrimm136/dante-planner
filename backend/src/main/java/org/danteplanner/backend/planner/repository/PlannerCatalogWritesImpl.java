package org.danteplanner.backend.planner.repository;

import jakarta.persistence.EntityManager;

import org.danteplanner.backend.planner.entity.PlannerCatalog;

class PlannerCatalogWritesImpl implements PlannerCatalogWrites {

    private final EntityManager entityManager;

    PlannerCatalogWritesImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public PlannerCatalog insert(LockedPlanner planner, PlannerCatalog row) {
        if (!row.getPlannerId().equals(planner.id())) {
            throw new IllegalArgumentException("catalog row " + row.getPlannerId() + " written under " + planner);
        }
        return entityManager.merge(row);
    }
}
