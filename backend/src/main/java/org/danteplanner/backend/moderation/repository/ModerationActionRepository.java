package org.danteplanner.backend.moderation.repository;

import org.springframework.data.repository.Repository;
import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ModerationActionRepository extends Repository<ModerationAction, Long>, ModerationActionInserts {

    List<ModerationAction> findAll();

    Optional<ModerationAction> findById(Long id);

    /**
     * <p>Ties on {@code createdAt} break by insertion order so the page is stable across reads
     * rather than left to the storage engine.</p>
     */
    @Query("SELECT a FROM ModerationAction a ORDER BY a.createdAt DESC, a.id ASC")
    List<ModerationAction> findRecent(Pageable pageable);

    Optional<ModerationAction> findFirstByTargetUuidAndActionTypeOrderByCreatedAtDesc(
            String targetUuid,
            ModerationActionType actionType
    );

    /**
     * <p>The actor foreign key is {@code ON DELETE RESTRICT}, so an account that ever moderated
     * cannot be removed while it owns rows here. The rows themselves are the audit record and
     * outlive the account.</p>
     */
    @Modifying
    @Query("UPDATE ModerationAction a SET a.actorId = :sentinelId WHERE a.actorId = :#{#purged.userId()}")
    int reassignActorToSentinel(@Param("purged") PurgeableAccount purged, @Param("sentinelId") Long sentinelId);
}
