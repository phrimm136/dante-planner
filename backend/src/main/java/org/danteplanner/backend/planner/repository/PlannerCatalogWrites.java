package org.danteplanner.backend.planner.repository;

import org.danteplanner.backend.planner.entity.PlannerCatalog;

public interface PlannerCatalogWrites {

    /**
     * The key is the planner's id, so no id-null guard can tell a new row from an existing one:
     * passing a row that already exists overwrites it.
     */
    PlannerCatalog insert(LockedPlanner planner, PlannerCatalog row);
}
