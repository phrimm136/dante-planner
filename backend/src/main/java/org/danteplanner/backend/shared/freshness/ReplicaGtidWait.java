package org.danteplanner.backend.shared.freshness;

import java.time.Duration;
import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;

import org.danteplanner.backend.shared.freshness.FreshnessReadGuard.GtidProgress;

public final class ReplicaGtidWait {

    private static final String WAIT_GTID_SQL = "SELECT WAIT_FOR_EXECUTED_GTID_SET(?, ?)";
    private static final double NANOS_PER_SECOND = 1_000_000_000d;
    private static final Integer APPLIED = 0;

    private ReplicaGtidWait() {
    }

    public static FreshnessReadGuard.GtidWait overJdbc() {
        return (source, gtidSet, bound) -> progress(new JdbcTemplate(source.dataSource()), gtidSet, bound);
    }

    public static GtidProgress progress(JdbcTemplate replica, String gtidSet, Duration bound) {
        return Objects.equals(replica.queryForObject(WAIT_GTID_SQL, Integer.class, gtidSet,
                bound.toNanos() / NANOS_PER_SECOND), APPLIED)
                ? GtidProgress.APPLIED
                : GtidProgress.NOT_YET_APPLIED;
    }
}
