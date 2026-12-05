package org.danteplanner.backend.planner.precondition;

import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.planner.exception.PlannerConcurrentWriteException;
import org.danteplanner.backend.planner.exception.PlannerIdCollisionException;
import org.danteplanner.backend.planner.exception.PlannerForbiddenException;
import org.danteplanner.backend.planner.api.PlannerMiss;
import org.danteplanner.backend.planner.api.PlannerNotFoundException;
import org.danteplanner.backend.planner.repository.PlannerOwnershipRow;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.Parsed;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

@Component
@Slf4j
public class PlannerOwnershipValidator {

    private record StoredOwner(Long userId, @Nullable Instant deletedAt) {

        static StoredOwner from(PlannerOwnershipRow row) {
            return new StoredOwner(row.getUserId(), row.getDeletedAt());
        }

        boolean isLive() {
            return deletedAt == null;
        }

        boolean isUser(Long id) {
            return userId.equals(id);
        }
    }

    @Parsed
    public record OwnedPlanner(StoredPlanner planner) {

        private static OwnedPlanner parse(StoredPlanner planner, Long userId) {
            if (!planner.userId().equals(userId)) {
                throw new PlannerForbiddenException(planner.id());
            }
            return new OwnedPlanner(planner);
        }
    }

    @Parsed
    public record LiveOwner(UUID plannerId) {

        private static LiveOwner parse(UUID id, Long userId, Option<StoredOwner> stored) {
            StoredOwner owner = stored.filter(StoredOwner::isLive).orElseThrow(() -> absent(id));
            if (!owner.isUser(userId)) {
                throw new PlannerForbiddenException(id);
            }
            return new LiveOwner(id);
        }
    }

    @Parsed
    public record LiveOwned(UUID plannerId) {

        private static LiveOwned parse(UUID id, Long userId, Option<StoredOwner> stored) {
            if (!(stored instanceof Option.Some<StoredOwner>(StoredOwner owner) && owner.isUser(userId) && owner.isLive())) {
                throw absent(id);
            }
            return new LiveOwned(id);
        }
    }

    @Parsed
    public record OwnLive(UUID plannerId) {

        private static OwnLive parse(UUID id, Long userId, Option<StoredOwner> stored) {
            return switch (stored) {
                case Option.Some<StoredOwner>(StoredOwner owner) when owner.isUser(userId) && owner.isLive() ->
                        new OwnLive(id);
                case Option.Some<StoredOwner>(StoredOwner owner) when owner.isUser(userId) -> {
                    log.warn("Planner {} is soft-deleted for user {} - cannot recreate", id, userId);
                    throw absent(id);
                }
                case Option.Some<StoredOwner>(StoredOwner owner) when owner.isLive() -> {
                    log.warn("Planner {} exists but belongs to another user (ID collision)", id);
                    throw new PlannerForbiddenException(id);
                }
                case Option.Some<StoredOwner> foreignDeleted -> throw new PlannerIdCollisionException(id);
                case Option.None<StoredOwner> vacant -> {
                    log.warn("Planner {} was neither claimed nor found for user {}", id, userId);
                    throw new PlannerConcurrentWriteException(id);
                }
            };
        }
    }

    public OwnedPlanner requireOwner(StoredPlanner planner, Long userId) {
        return OwnedPlanner.parse(planner, userId);
    }

    public LiveOwner requireLiveOwner(UUID id, Long userId, Option<PlannerOwnershipRow> ownership) {
        return LiveOwner.parse(id, userId, ownership.map(StoredOwner::from));
    }

    public LiveOwned requireLiveOwnedBy(UUID id, Long userId, Option<PlannerOwnershipRow> ownership) {
        return LiveOwned.parse(id, userId, ownership.map(StoredOwner::from));
    }

    public OwnLive requireOwnLive(UUID id, Long userId, Option<PlannerOwnershipRow> ownership) {
        return OwnLive.parse(id, userId, ownership.map(StoredOwner::from));
    }

    private static PlannerNotFoundException absent(UUID id) {
        return new PlannerNotFoundException(new PlannerMiss.Absent(id));
    }
}
