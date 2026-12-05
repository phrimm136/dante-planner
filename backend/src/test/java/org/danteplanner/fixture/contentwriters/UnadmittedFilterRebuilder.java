package org.danteplanner.fixture.contentwriters;

import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository;

import org.danteplanner.backend.planner.repository.LockedPlanner;

public class UnadmittedFilterRebuilder {

    public void rebuild(PlannerEntityFilterRepository repository, LockedPlanner planner) {
        repository.rebuildPlannerFilters(planner, 5);
    }
}
