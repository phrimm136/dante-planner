package org.danteplanner.backend.shared.outbox.repository;

import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.util.Assert;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DomainEventRepository extends JpaRepository<DomainEvent, Long> {

    @Modifying
    @Query("UPDATE DomainEvent e SET e.dispatchedAt = :at WHERE e.id = :id AND e.dispatchedAt IS NULL")
    int claim(@Param("id") Long id, @Param("at") Instant at);

    @Query(value = """
            SELECT id FROM domain_events
            WHERE dispatched_at IS NULL AND created_at < :cutoff AND attempts < :cap
              AND (leased_until IS NULL OR leased_until < :now)
              AND event_type IN (:types)
            ORDER BY created_at
            LIMIT :limit
            """, nativeQuery = true)
    List<Long> undispatchedIdsOlderThan(@Param("cutoff") Instant cutoff, @Param("cap") int cap,
            @Param("now") Instant now, @Param("types") Collection<String> types, @Param("limit") int limit);

    @Modifying
    @Query("UPDATE DomainEvent e SET e.leasedUntil = :until, e.attempts = e.attempts + 1 "
            + "WHERE e.id = :id AND e.dispatchedAt IS NULL AND e.attempts < :cap "
            + "AND (e.leasedUntil IS NULL OR e.leasedUntil < :now)")
    int tryLease(@Param("id") Long id, @Param("now") Instant now, @Param("until") Instant until,
            @Param("cap") int cap);

    @Modifying
    @Query("UPDATE DomainEvent e SET e.leasedUntil = NULL WHERE e.id = :id AND e.leasedUntil = :until")
    int releaseLease(@Param("id") Long id, @Param("until") Instant until);

    @Query("SELECT e.attempts FROM DomainEvent e WHERE e.id = :id")
    Optional<Integer> attemptsOf(@Param("id") Long id);

    default DomainEvent insert(DomainEvent event) {
        Assert.isNull(event.getId(), "insert() takes new rows only");
        return save(event);
    }
}
