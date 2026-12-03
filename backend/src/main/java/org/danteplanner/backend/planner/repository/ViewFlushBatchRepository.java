package org.danteplanner.backend.planner.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.UUID;

import org.danteplanner.backend.planner.entity.ViewFlushBatch;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ViewFlushBatchRepository extends JpaRepository<ViewFlushBatch, UUID> {

    @Modifying
    @Query(value = "INSERT IGNORE INTO view_flush_batches (batch_id, applied_at) "
            + "VALUES (:batchId, CURRENT_TIMESTAMP(6))", nativeQuery = true)
    int insertBatch(@Param("batchId") UUID batchId);

    @Modifying
    @Query("DELETE FROM ViewFlushBatch b WHERE b.appliedAt < :cutoff")
    int deleteAppliedBefore(@Param("cutoff") Instant cutoff);

    @Modifying
    @Query("DELETE FROM ViewFlushBatch b WHERE b.appliedAt < :cutoff AND b.batchId NOT IN :pending")
    int deleteAppliedBeforeExcept(@Param("cutoff") Instant cutoff, @Param("pending") Collection<UUID> pending);
}
