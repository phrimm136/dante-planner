package org.danteplanner.fixture.gatedrepository;

import java.util.Optional;

import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.shared.lock.UnlockedByDecision;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;

public final class GatedRepositoryFixtures {

    private GatedRepositoryFixtures() {
    }

    @Entity
    @Table(name = "users")
    public static class GatedRow {

        @Id
        private Long id;
    }

    @Entity
    @Table(name = "planner_content")
    public static class AggregateRow {

        @Id
        private Long id;
    }

    @Entity
    @Table(name = "view_flush_batches")
    public static class FreeRow {

        @Id
        private Long id;
    }

    public interface CrudGatedRepository extends JpaRepository<GatedRow, Long> {
    }

    public interface FreeRepository extends JpaRepository<FreeRow, Long> {
    }

    public interface RowInserts {

        void insertRow(LockedPlanner planner, GatedRow row);

        void insertUnread(LockedPlanner planner, GatedRow row);

        void insertAggregate(HeldAccount held, AggregateRow row);
    }

    public static final class RowInsertsImpl implements RowInserts {

        private final EntityManager entityManager;

        RowInsertsImpl(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        @Override
        public void insertRow(LockedPlanner planner, GatedRow row) {
            planner.id();
            entityManager.persist(row);
        }

        @Override
        public void insertUnread(LockedPlanner planner, GatedRow row) {
            entityManager.persist(row);
        }

        @Override
        public void insertAggregate(HeldAccount held, AggregateRow row) {
            held.userId();
            entityManager.persist(row);
        }
    }

    public interface BareGatedRepository extends Repository<GatedRow, Long>, RowInserts {

        Optional<GatedRow> findById(Long id);

        @Modifying
        @Query("UPDATE GatedRow r SET r.id = r.id WHERE r.id = :id")
        int unproven(@Param("id") Long id);

        @Modifying
        @Query("UPDATE GatedRow r SET r.id = r.id WHERE r.id = :#{#held.userId()}")
        int proven(@Param("held") HeldAccount held);

        @Modifying
        @Query("UPDATE GatedRow r SET r.id = r.id WHERE r.id = :id")
        int unread(@Param("held") HeldAccount held, @Param("id") Long id);

        @Modifying
        @Query("UPDATE GatedRow r SET r.id = r.id WHERE r.id = :id AND r.id <> :#{#held.userId()}")
        int excluding(@Param("held") HeldAccount held, @Param("id") Long id);

        @Modifying
        @Query("UPDATE GatedRow r SET r.id = :#{#held.userId()} WHERE r.id = :id")
        int forAnotherRow(@Param("held") HeldAccount held, @Param("id") Long id);

        @Modifying
        @UnlockedByDecision("a fixture write no lock orders")
        @Query("UPDATE GatedRow r SET r.id = r.id WHERE r.id = :id")
        int decided(@Param("id") Long id);

        @Modifying
        @UnlockedByDecision(" ")
        @Query("UPDATE GatedRow r SET r.id = r.id WHERE r.id = :id")
        int blank(@Param("id") Long id);

        void deleteById(Long id);
    }

    public interface AggregateRepository extends Repository<AggregateRow, Long> {

        @Modifying
        @UnlockedByDecision("a fixture write of an aggregate table")
        @Query("UPDATE AggregateRow r SET r.id = r.id WHERE r.id = :id")
        int decided(@Param("id") Long id);

        @Modifying
        @Query("DELETE FROM AggregateRow r WHERE r.id = :#{#purged.userId()}")
        int deleteAllOwnedBy(@Param("purged") PurgeableAccount purged);
    }
}
