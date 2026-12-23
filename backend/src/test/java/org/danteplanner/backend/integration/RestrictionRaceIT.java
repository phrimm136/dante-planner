package org.danteplanner.backend.integration;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.comment.dto.CreateCommentRequest;
import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.comment.service.CommentCommandService;
import org.danteplanner.backend.comment.service.CommentEngagementService;
import org.danteplanner.backend.moderation.api.dto.CommentReportRequest;
import org.danteplanner.backend.moderation.service.UserModerationService;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.shared.restriction.RestrictionDutyInterceptor;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.StoredComments;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.Rejections.assertRejected;

class RestrictionRaceIT extends ExclusiveDatabaseSupport {

    private static final String BANNED_CODE = "USER_BANNED";

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerCommentRepository commentRepository;

    @Autowired
    private CommentCommandService commentCommandService;

    @Autowired
    private CommentEngagementService commentEngagementService;

    @Autowired
    private UserModerationService userModerationService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DataSource dataSource;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Autowired
    private RestrictionDutyInterceptor restrictionDutyInterceptor;

    private final ExecutorService racer = Executors.newSingleThreadExecutor();

    private JdbcTemplate jdbc;
    private TransactionTemplate readCommitted;
    private User admin;
    private User reader;
    private StoredPlanner planner;
    private PlannerComment comment;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        admin = TestDataFactory.createAdmin(userRepository, "restriction-race-admin@example.com");
        User author = TestDataFactory.createTestUser(userRepository, "restriction-race-author@example.com");
        reader = TestDataFactory.createTestUser(userRepository, "restriction-race-reader@example.com");
        planner = TestDataFactory.createTestPlanner(plannerSeeds, author, true);
        comment = StoredComments.save(transactionManager, commentRepository, jdbc,
                new PlannerComment(planner.id(), author.getId(), null, 0), "a comment to engage with");
    }

    @AfterEach
    void stopRacer() {
        racer.shutdownNow();
        SecurityContextHolder.clearContext();
    }

    @Test
    void createComment_WhenABanHoldsTheAuthorsRow_WaitsAndIsRefusedAndWritesNothing() {
        refusedWhileABanHoldsTheReader("createComment", () -> commentCommandService.createComment(planner.id(),
                reader.getId(), UUID.randomUUID(), new CreateCommentRequest("written while the ban was pending", null)));

        assertThat(count("SELECT COUNT(*) FROM planner_comments WHERE user_id = ?")).isZero();
    }

    @Test
    void createComment_WhenItsTransactionHoldsTheAuthorFirst_TheBanWaitsAndTheCommentPrecedesIt() throws Exception {
        CompletableFuture<Object> ban = asRequest("createComment", reader, () -> LockWaits.secondWaitsForFirst(
                readCommitted, jdbc, racer,
                () -> commentCommandService.createComment(planner.id(), reader.getId(), UUID.randomUUID(),
                        new CreateCommentRequest("written before the ban", null)),
                () -> userModerationService.banUser(admin.getId(), reader.getId(), "spam"),
                "the ban waiting for the comment's transaction"));

        Hang.get(ban, "the ban settling after the comment committed");

        assertThat(count("SELECT COUNT(*) FROM planner_comments WHERE user_id = ?")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM users WHERE id = ? AND banned_at IS NOT NULL")).isEqualTo(1);
    }

    @Test
    void castUpvote_WhenABanHoldsTheVotersRow_WaitsAndIsRefusedAndWritesNothing() {
        refusedWhileABanHoldsTheReader("castUpvote",
                () -> commentEngagementService.castUpvote(comment.getPublicId(), reader.getId()));

        assertThat(count("SELECT COUNT(*) FROM planner_comment_votes WHERE user_id = ?")).isZero();
    }

    @Test
    void reportComment_WhenABanHoldsTheReportersRow_WaitsAndIsRefusedAndWritesNothing() {
        refusedWhileABanHoldsTheReader("reportComment", () -> commentEngagementService.reportComment(
                comment.getPublicId(), reader.getId(), new CommentReportRequest("spam")));

        assertThat(count("SELECT COUNT(*) FROM planner_comment_reports WHERE reporter_id = ?")).isZero();
    }

    private void refusedWhileABanHoldsTheReader(String handlerName, Supplier<Object> write) {
        CompletableFuture<Object> refused = LockWaits.secondWaitsForFirst(readCommitted, jdbc, racer,
                () -> userModerationService.banUser(admin.getId(), reader.getId(), "spam"),
                body -> asRequest(handlerName, reader, body), write,
                "the " + handlerName + " request waiting for the ban's transaction");

        assertRejected(() -> {
            try {
                Hang.get(refused, "the request settling after the ban committed");
            } catch (ExecutionException failure) {
                throw failure.getCause();
            }
        }).withCode(BANNED_CODE).satisfies(rejection -> assertThat(rejection.getStatusCode().value()).isEqualTo(403));
    }

    private <T> T asRequest(String handlerName, User principal, Supplier<T> body) {
        HandlerMethod handler = handlerMapping.getHandlerMethods().values().stream()
                .filter(candidate -> candidate.getMethod().getName().equals(handlerName))
                .findFirst()
                .orElseThrow();
        MockHttpServletRequest request = new MockHttpServletRequest();
        RequestAttributes previousRequest = RequestContextHolder.getRequestAttributes();
        SecurityContext previousSecurity = SecurityContextHolder.getContext();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(principal.getId(), null, List.of()));
        SecurityContextHolder.setContext(context);
        try {
            restrictionDutyInterceptor.preHandle(request, new MockHttpServletResponse(), handler);
            return body.get();
        } finally {
            RequestContextHolder.setRequestAttributes(previousRequest);
            SecurityContextHolder.setContext(previousSecurity);
        }
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class, reader.getId());
    }
}
