package org.danteplanner.backend.planner.repository;

import java.util.UUID;

import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;

@Parsed
public record LockedPlanner(UUID id) {

    public static LockedPlanner of(Witness witness, UUID id) {
        return new LockedPlanner(witness.planner(id).id());
    }
}
