package org.danteplanner.backend.planner.repository;

import java.util.UUID;

public interface PlannerLocks {

    LockedPlanner lock(UUID plannerId);
}
