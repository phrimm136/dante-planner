package org.danteplanner.backend.moderation.service;

import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.api.ModerationTargetType;
import org.danteplanner.backend.moderation.api.StaffMember;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.moderation.api.CommentModerationTarget;
import org.danteplanner.backend.moderation.api.ModeratedComment;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Moderator deletion of any comment, regardless of authorship.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CommentModerationService {

    private final ModerationPolicy moderationPolicy;
    private final CommentModerationTarget commentTarget;
    private final ModerationAuditService auditService;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public WriteOutcome deleteCommentByPublicId(Long actorId, UUID commentPublicId, String reason) {
        StaffMember actor = moderationPolicy.requireActor(actorId, ModerationActionType.DELETE_COMMENT);
        ModeratedComment comment = commentTarget.requireByPublicId(commentPublicId);

        WriteOutcome deleted = commentTarget.softDelete(comment.id());
        switch (deleted) {
            case APPLIED -> {
                auditService.record(actor, comment.publicId().toString(),
                        ModerationActionType.DELETE_COMMENT, ModerationTargetType.COMMENT, reason);
                log.info("Moderator {} deleted comment {} with reason: {}", actorId, commentPublicId, reason);
            }
            case NOTHING -> log.info("Moderator {} attempted delete of already-deleted comment {} (idempotent)",
                    actorId, commentPublicId);
        }
        return deleted;
    }
}
