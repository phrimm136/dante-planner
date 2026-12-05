package org.danteplanner.backend.comment.repository;

import org.springframework.data.repository.Repository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import org.danteplanner.backend.comment.entity.PlannerCommentContent;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.lock.UnlockedByDecision;

import java.time.Instant;

public interface PlannerCommentContentRepository extends Repository<PlannerCommentContent, Long> {

    @Modifying
    @Query(value = "INSERT INTO planner_comment_content (comment_id, content) "
            + "SELECT c.id, :content FROM planner_comments c "
            + "WHERE c.id = :commentId AND c.user_id = :#{#author.userId()}",
            nativeQuery = true)
    int insertContent(@Param("author") UnrestrictedMember author, @Param("commentId") Long commentId, @Param("content") String content);

    @Modifying
    @Query("""
        UPDATE PlannerCommentContent t SET t.content = :content, t.editedAt = :editedAt
        WHERE t.commentId = :commentId AND t.deletedAt IS NULL
          AND t.commentId IN (SELECT c.id FROM PlannerComment c WHERE c.userId = :#{#author.userId()})
        """)
    int edit(@Param("author") UnrestrictedMember author, @Param("commentId") Long commentId, @Param("content") String content,
            @Param("editedAt") Instant editedAt);

    @Modifying
    @UnlockedByDecision("withdrawing a comment is open to its restricted author and to moderators alike,"
            + " an idempotent conditional UPDATE")
    @Query("""
        UPDATE PlannerCommentContent t SET t.content = :deletedContent, t.deletedAt = :deletedAt
        WHERE t.commentId = :commentId AND t.deletedAt IS NULL
        """)
    int withdraw(@Param("commentId") Long commentId, @Param("deletedContent") String deletedContent,
            @Param("deletedAt") Instant deletedAt);

    @Modifying
    @UnlockedByDecision("the author's own notification choice, which a restriction does not withdraw")
    @Query("""
        UPDATE PlannerCommentContent t SET t.authorNotifications = :setting WHERE t.commentId = :commentId
        """)
    int setAuthorNotifications(@Param("commentId") Long commentId, @Param("setting") NotificationSetting setting);
}
