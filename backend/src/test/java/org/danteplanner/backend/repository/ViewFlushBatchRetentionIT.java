package org.danteplanner.backend.repository;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.integration.ExclusiveDatabaseSupport;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.repository.ViewFlushBatchRepository;
import org.danteplanner.backend.planner.service.ViewCountFlushService;
import org.danteplanner.backend.planner.service.ViewFlushBatchRetentionService;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;

class ViewFlushBatchRetentionIT extends ExclusiveDatabaseSupport {

    private static final Instant NOW = Instant.parse("2026-11-26T00:00:00Z");

    @Autowired
    private ViewFlushBatchRepository viewFlushBatchRepository;

    @Autowired
    private ViewCountFlushService viewCountFlushService;

    @Autowired
    private PlannerStatsRepository plannerStatsRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void purgeExpired_WhenNoBatchIsPending_DeletesOnlyRecordsAppliedOver7DaysAgo() {
        UUID expired = batch(daysAgo(8));
        UUID justExpired = batch(daysAgo(7).minus(1, ChronoUnit.MICROS));
        UUID atTheCutoff = batch(daysAgo(7));
        UUID kept = batch(daysAgo(6));

        purgeExpired(Set.of());

        assertThat(viewFlushBatchRepository.existsById(expired)).isFalse();
        assertThat(viewFlushBatchRepository.existsById(justExpired)).isFalse();
        assertThat(viewFlushBatchRepository.existsById(atTheCutoff)).isTrue();
        assertThat(viewFlushBatchRepository.existsById(kept)).isTrue();
    }

    @Test
    void purgeExpired_WhenAnExpiredBatchIsPending_KeepsItsRecord() {
        UUID pending = batch(daysAgo(30));
        UUID unlisted = batch(daysAgo(30));

        purgeExpired(Set.of(pending));

        assertThat(viewFlushBatchRepository.existsById(pending)).isTrue();
        assertThat(viewFlushBatchRepository.existsById(unlisted)).isFalse();
    }

    @Test
    void applyBatch_WhenItsKeptRecordIsReplayedAfterAPurge_AddsNoViews() {
        User owner = TestDataFactory.createTestUser(userRepository, "view-batch-retention@example.com");
        StoredPlanner planner = TestDataFactory.planner(owner).published(true).save(plannerSeeds);
        plannerStatsRepository.save(PlannerStats.builder().plannerId(planner.id()).viewCount(5).build());
        UUID pending = batch(daysAgo(30));

        purgeExpired(Set.of(pending));
        viewCountFlushService.applyBatch(pending, Map.of(planner.id(), 3));

        assertThat(plannerStatsRepository.findById(planner.id()).map(PlannerStats::getViewCount)).contains(5);
    }

    @Test
    void purgeExpired_WhenDeclared_RunsAtReadCommitted() throws NoSuchMethodException {
        Method purge = ViewFlushBatchRetentionService.class.getMethod("purgeExpired", Set.class);

        Transactional declared = purge.getAnnotation(Transactional.class);

        assertThat(declared).isNotNull();
        assertThat(declared.isolation()).isEqualTo(Isolation.READ_COMMITTED);
    }

    private void purgeExpired(Set<UUID> pending) {
        ViewFlushBatchRetentionService service =
                new ViewFlushBatchRetentionService(viewFlushBatchRepository, Clock.fixed(NOW, ZoneOffset.UTC));
        transactionTemplate.executeWithoutResult(status -> service.purgeExpired(pending));
    }

    private static Instant daysAgo(int days) {
        return NOW.minus(days, ChronoUnit.DAYS);
    }

    private UUID batch(Instant appliedAt) {
        UUID batchId = UUID.randomUUID();
        transactionTemplate.executeWithoutResult(status -> {
            viewFlushBatchRepository.insertBatch(batchId);
            entityManager
                    .createNativeQuery("UPDATE view_flush_batches SET applied_at = :appliedAt "
                            + "WHERE batch_id = UUID_TO_BIN(:batchId)")
                    .setParameter("appliedAt", appliedAt)
                    .setParameter("batchId", batchId.toString())
                    .executeUpdate();
        });
        return batchId;
    }
}
