package org.danteplanner.backend.support;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.util.Objects;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;

public final class StoredComments {

    private static final String INSERT = "INSERT INTO planner_comments (public_id, planner_id, user_id, "
            + "parent_comment_id, depth) VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?)";

    private StoredComments() {
    }

    public static PlannerComment save(PlatformTransactionManager transactions, PlannerCommentRepository repository,
            JdbcOperations jdbc, PlannerComment comment, String content) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(INSERT, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, comment.getPlannerId().toString());
            statement.setLong(3, comment.getUserId());
            if (comment.getParentCommentId() == null) {
                statement.setNull(4, Types.BIGINT);
            } else {
                statement.setLong(4, comment.getParentCommentId());
            }
            statement.setInt(5, comment.getDepth());
            return statement;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey()).longValue();
        jdbc.update("INSERT INTO planner_comment_content (comment_id, content) VALUES (?, ?)", id, content);
        jdbc.update("INSERT INTO planner_comment_stats (comment_id) VALUES (?)", id);
        return new TransactionTemplate(transactions).execute(status -> repository.findById(id).orElseThrow());
    }

    public static void split(JdbcOperations jdbc, Long commentId) {
        jdbc.update("INSERT INTO planner_comment_content (comment_id, content, edited_at, deleted_at, "
                + "author_notifications_enabled) SELECT id, content, edited_at, deleted_at, "
                + "author_notifications_enabled FROM planner_comments WHERE id = ?", commentId);
        jdbc.update("INSERT INTO planner_comment_stats (comment_id, upvote_count) "
                + "SELECT id, upvote_count FROM planner_comments WHERE id = ?", commentId);
    }
}
