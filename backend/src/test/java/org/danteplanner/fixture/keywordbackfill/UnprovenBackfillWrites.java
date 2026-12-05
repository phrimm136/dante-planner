package org.danteplanner.fixture.keywordbackfill;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

import org.danteplanner.backend.planner.repository.LockedPlanner;

public class UnprovenBackfillWrites {

    private final JdbcTemplate jdbc;

    public UnprovenBackfillWrites(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public int refreshByBareId(UUID plannerId) {
        return jdbc.update("UPDATE planner_catalog SET selected_keywords = NULL WHERE planner_id = UUID_TO_BIN(?)",
                plannerId.toString());
    }

    public int refreshWithAnUnreadLock(LockedPlanner planner, UUID plannerId) {
        return jdbc.update("UPDATE planner_catalog SET selected_keywords = NULL WHERE planner_id = UUID_TO_BIN(?)",
                plannerId.toString());
    }

    public int refreshUnderTheLock(LockedPlanner planner) {
        return jdbc.update("UPDATE planner_catalog SET selected_keywords = NULL WHERE planner_id = UUID_TO_BIN(?)",
                planner.id().toString());
    }
}
