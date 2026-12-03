package org.danteplanner.backend.planner.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.planner.repository.ViewFlushBatchRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

/**
 * How long an applied view batch is remembered: a record only stops a batch replayed from Redis
 * after a crash being counted twice, so it may go once Redis no longer lists the batch, and the
 * purge reads at READ COMMITTED so its unindexed scan holds no lock the flush's insert waits on.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ViewFlushBatchRetentionService {

    private static final int APPLIED_RETENTION_DAYS = 7;

    private final ViewFlushBatchRepository viewFlushBatchRepository;
    private final Clock clock;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void purgeExpired(Set<UUID> pending) {
        Instant cutoff = clock.instant().minus(APPLIED_RETENTION_DAYS, ChronoUnit.DAYS);

        int deleted = switch (Pending.of(pending)) {
            case NONE -> viewFlushBatchRepository.deleteAppliedBefore(cutoff);
            case SOME -> viewFlushBatchRepository.deleteAppliedBeforeExcept(cutoff, pending);
        };

        log.info("View batch cleanup complete: {} deleted", deleted);
    }

    private enum Pending {
        NONE,
        SOME;

        static Pending of(Set<UUID> pending) {
            return pending.isEmpty() ? NONE : SOME;
        }
    }
}
