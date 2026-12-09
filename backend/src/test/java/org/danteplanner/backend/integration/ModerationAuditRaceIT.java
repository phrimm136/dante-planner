package org.danteplanner.backend.integration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.comment.service.CommentCommandService;
import org.danteplanner.backend.moderation.service.CommentModerationService;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.StoredComments;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;

class ModerationAuditRaceIT extends ExclusiveDatabaseSupport {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerCommentRepository commentRepository;

    @Autowired
    private CommentCommandService commentCommandService;

    @Autowired
    private CommentModerationService commentModerationService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DataSource dataSource;

    private final ExecutorService racer = Executors.newSingleThreadExecutor();

    private JdbcTemplate jdbc;
    private TransactionTemplate readCommitted;
    private User author;
    private User moderator;
    private PlannerComment comment;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        author = TestDataFactory.createTestUser(userRepository, "audit-race-author@example.com");
        moderator = TestDataFactory.createModerator(userRepository, "audit-race-moderator@example.com");
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, author, true);
        comment = StoredComments.save(transactionManager, commentRepository, jdbc,
                new PlannerComment(planner.id(), author.getId(), null, 0), "a comment both will delete");
    }

    @AfterEach
    void stopRacer() {
        racer.shutdownNow();
    }

    @Test
    void deleteCommentByPublicId_WhenTheAuthorsDeleteHoldsTheComment_WaitsAndRecordsNoAuditRow() throws Exception {
        secondWaitsForFirst(
                () -> commentCommandService.deleteComment(comment.getPublicId(), author.getId()),
                () -> commentModerationService.deleteCommentByPublicId(
                        moderator.getId(), comment.getPublicId(), "spam"),
                "the moderator's delete waiting for the author's");

        assertThat(auditRows()).isZero();
        assertThat(deleted()).isTrue();
    }

    @Test
    void deleteCommentByPublicId_WhenItHoldsTheCommentBeforeTheAuthorsDelete_RecordsOneAuditRow() throws Exception {
        secondWaitsForFirst(
                () -> commentModerationService.deleteCommentByPublicId(
                        moderator.getId(), comment.getPublicId(), "spam"),
                () -> commentCommandService.deleteComment(comment.getPublicId(), author.getId()),
                "the author's delete waiting for the moderator's");

        assertThat(auditRows()).isEqualTo(1);
        assertThat(deleted()).isTrue();
    }

    private void secondWaitsForFirst(Runnable first, Runnable second, String what) throws Exception {
        Hang.get(LockWaits.secondWaitsForFirst(readCommitted, jdbc, racer, first, () -> {
            second.run();
            return what;
        }, what), what + " settling");
    }

    private int auditRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM moderation_actions WHERE target_uuid = ?",
                Integer.class, comment.getPublicId().toString());
    }

    private boolean deleted() {
        return jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM planner_comment_content WHERE comment_id = ?",
                Boolean.class, comment.getId());
    }
}
