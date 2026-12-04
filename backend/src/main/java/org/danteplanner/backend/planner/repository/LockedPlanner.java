package org.danteplanner.backend.planner.repository;

import java.util.UUID;

import org.danteplanner.backend.shared.failure.Parsed;

@Parsed
public record LockedPlanner(UUID id) {

    static LockedPlanner of(UUID id) {
        return new LockedPlanner(id);
    }
}
