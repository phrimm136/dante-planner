package org.danteplanner.backend.controller;


import javax.sql.DataSource;

import jakarta.servlet.http.Cookie;
import org.danteplanner.backend.comment.repository.CommentRow;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.StoredComments;
import org.danteplanner.backend.integration.SharedMySqlContainerSupport;
import org.junit.jupiter.api.Tag;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.notification.entity.Notification;
import org.danteplanner.backend.notification.api.NotificationType;
import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.notification.repository.NotificationRepository;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.moderation.repository.PlannerCommentReportRepository;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.shared.util.CommentConstants;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.AccountRows;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class CommentControllerIT extends SharedMySqlContainerSupport {

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerCommentRepository commentRepository;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private PlannerCommentReportRepository commentReportRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    private User testUser;
    private User otherUser;
    private StoredPlanner publishedPlanner;
    private StoredPlanner unpublishedPlanner;
    private String accessToken;
    private String otherUserAccessToken;

    @BeforeEach
    void setUp() {

        testUser = TestDataFactory.createTestUser(userRepository, "test@example.com");
        otherUser = TestDataFactory.createTestUser(userRepository, "other@example.com");
        publishedPlanner = TestDataFactory.createTestPlanner(plannerSeeds, testUser, true);
        unpublishedPlanner = TestDataFactory.createTestPlanner(plannerSeeds, testUser, false);

        accessToken = TestDataFactory.generateAccessToken(jwtTokenService, testUser);
        otherUserAccessToken = TestDataFactory.generateAccessToken(jwtTokenService, otherUser);
    }

    private Cookie accessTokenCookie() {
        return AuthCookies.accessToken(accessToken);
    }

    private Cookie otherUserAccessTokenCookie() {
        return AuthCookies.accessToken(otherUserAccessToken);
    }

    private PlannerComment createComment(Long parentId, int expectedDepth) {
        PlannerComment comment = new PlannerComment(
                publishedPlanner.id(),
                testUser.getId(),
                parentId,
                expectedDepth
        );
        return StoredComments.save(transactionManager, commentRepository, new JdbcTemplate(dataSource), comment, "Test comment content");
    }

    @Nested
    class GetCommentsTests {

        @Test
        void getComments_WhenPublishedPlanner_Returns200() throws Exception {
            createComment(null, 0);

            mockMvc.perform(get("/api/planner/{id}/comments", publishedPlanner.id()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$").isArray())
                    .andExpect(jsonPath("$[0].content").value("Test comment content"));
        }

        @Test
        void getComments_WhenUnpublishedPlanner_Returns404() throws Exception {
            mockMvc.perform(get("/api/planner/{id}/comments", unpublishedPlanner.id())
                            .cookie(otherUserAccessTokenCookie()))
                    .andExpect(status().isNotFound());
        }


        @Test
        void getComments_WhenLeafAuthorDeactivated_ServesTheLeafWithHiddenBodyAndMaskedNameAndKeepsTheRowContent() throws Exception {
            PlannerComment leaf = StoredComments.save(transactionManager, commentRepository, new JdbcTemplate(dataSource), new PlannerComment(
                    publishedPlanner.id(), otherUser.getId(), null, 0), "still here");
            AccountRows.softDelete(transactionTemplate, userRepository,
                    otherUser.getId(), Instant.now(), Instant.now().plus(Duration.ofDays(30)));

            mockMvc.perform(get("/api/planner/{id}/comments", publishedPlanner.id()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].id").value(leaf.getPublicId().toString()))
                    .andExpect(jsonPath("$[0].content").value(CommentConstants.DELETED_CONTENT))
                    .andExpect(jsonPath("$[0].authorEpithet").value(CommentConstants.DELETED_CONTENT))
                    .andExpect(jsonPath("$[0].authorSuffix").value(CommentConstants.DELETED_CONTENT));

            assertThat(commentRepository.findRowById(leaf.getId()).orElseThrow().content())
                    .isEqualTo("still here");
        }

        @Test
        void getComments_WhenParentAuthorDeactivated_ServesTheReply() throws Exception {
            PlannerComment parent = StoredComments.save(transactionManager, commentRepository, new JdbcTemplate(dataSource), new PlannerComment(
                    publishedPlanner.id(), otherUser.getId(), null, 0), "still here");
            PlannerComment reply = StoredComments.save(transactionManager, commentRepository, new JdbcTemplate(dataSource), new PlannerComment(
                    publishedPlanner.id(), testUser.getId(), parent.getId(), 1), "a reply");
            AccountRows.softDelete(transactionTemplate, userRepository,
                    otherUser.getId(), Instant.now(), Instant.now().plus(Duration.ofDays(30)));

            mockMvc.perform(get("/api/planner/{id}/comments", publishedPlanner.id()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].id").value(parent.getPublicId().toString()))
                    .andExpect(jsonPath("$[0].content").value(CommentConstants.DELETED_CONTENT))
                    .andExpect(jsonPath("$[0].replies[0].id").value(reply.getPublicId().toString()))
                    .andExpect(jsonPath("$[0].replies[0].content").value("a reply"));
        }

        @Test
        void getComments_WhenNoComments_ReturnsEmptyArray() throws Exception {
            mockMvc.perform(get("/api/planner/{id}/comments", publishedPlanner.id()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$").isArray())
                    .andExpect(jsonPath("$").isEmpty());
        }
    }

    @Nested
    class CreateCommentTests {

        @Test
        void createComment_WhenValidTopLevel_Returns201() throws Exception {
            String requestBody = "{\"content\":\"New comment\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").exists())
                    .andExpect(jsonPath("$.createdAt").exists());
        }

        @Test
        void createComment_WhenParent_SetsCorrectDepth() throws Exception {
            PlannerComment parent = createComment(null, 0);

            String requestBody = "{\"content\":\"Reply\",\"parentCommentId\":\"" + parent.getPublicId() + "\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").exists());

            // Verify depth in database
            List<CommentRow> comments = commentRepository.findByPlannerId(publishedPlanner.id());
            CommentRow reply = comments.stream()
                    .filter(c -> c.parentCommentId() != null)
                    .findFirst()
                    .orElseThrow();
            assertThat(reply.depth()).isEqualTo(1);
        }

        @Test
        void createComment_WhenUnauthenticated_Returns401() throws Exception {
            String requestBody = "{\"content\":\"Test\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void createComment_WhenUnpublishedPlanner_Returns403() throws Exception {
            String requestBody = "{\"content\":\"Test\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", unpublishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(otherUserAccessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isNotFound());
        }

        @Test
        void createComment_WhenEmptyContent_Returns400() throws Exception {
            String requestBody = "{\"content\":\"\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void createComment_WhenTopLevel_HasDepth0() throws Exception {
            String requestBody = "{\"content\":\"Top-level\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").exists());

            // Verify depth in database
            List<CommentRow> comments = commentRepository.findByPlannerId(publishedPlanner.id());
            assertThat(comments).hasSize(1);
            assertThat(comments.get(0).depth()).isEqualTo(0);
        }

        @Test
        void createComment_WhenReplies_IncrementDepth() throws Exception {
            PlannerComment depth0 = createComment(null, 0);
            String requestBody1 = "{\"content\":\"Depth 1\",\"parentCommentId\":\"" + depth0.getPublicId() + "\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody1))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").exists());

            // Verify depth in database
            List<CommentRow> comments = commentRepository.findByPlannerId(publishedPlanner.id());
            CommentRow reply = comments.stream()
                    .filter(c -> c.parentCommentId() != null)
                    .findFirst()
                    .orElseThrow();
            assertThat(reply.depth()).isEqualTo(1);
        }

        @Test
        void createComment_WhenDepth6_IsAllowed() throws Exception {
            PlannerComment depth0 = createComment(null, 0);
            PlannerComment depth1 = createComment(depth0.getId(), 1);
            PlannerComment depth2 = createComment(depth1.getId(), 2);
            PlannerComment depth3 = createComment(depth2.getId(), 3);
            PlannerComment depth4 = createComment(depth3.getId(), 4);
            PlannerComment depth5 = createComment(depth4.getId(), 5);

            String requestBody = "{\"content\":\"Depth 6 reply\",\"parentCommentId\":\"" + depth5.getPublicId() + "\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").exists());

            // Verify depth in database - no flattening with MAX_DEPTH=MAX_VALUE
            List<CommentRow> allComments = commentRepository.findByPlannerId(publishedPlanner.id());
            CommentRow reply = allComments.stream()
                    .filter(c -> c.content().equals("Depth 6 reply"))
                    .findFirst()
                    .orElseThrow();
            assertThat(reply.depth()).isEqualTo(6);
            assertThat(reply.parentCommentId()).isEqualTo(depth5.getId());
        }

        @Test
        void createComment_WhenDepth6_HasCorrectParent() throws Exception {
            PlannerComment depth0 = createComment(null, 0);
            PlannerComment depth1 = createComment(depth0.getId(), 1);
            PlannerComment depth2 = createComment(depth1.getId(), 2);
            PlannerComment depth3 = createComment(depth2.getId(), 3);
            PlannerComment depth4 = createComment(depth3.getId(), 4);
            PlannerComment depth5 = createComment(depth4.getId(), 5);

            String requestBody = "{\"content\":\"Depth 6 comment\",\"parentCommentId\":\"" + depth5.getPublicId() + "\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").exists());

            List<CommentRow> allComments = commentRepository.findByPlannerId(publishedPlanner.id());
            // With MAX_DEPTH=MAX_VALUE, there's 1 comment at each depth 0-6
            long depth6Count = allComments.stream().filter(c -> c.depth() == 6).count();
            assertThat(depth6Count).isEqualTo(1);
        }

        @Test
        void createComment_WhenReplyToComment_CreatesNotification() throws Exception {
            PlannerComment parentComment = createComment(null, 0);

            String requestBody = "{\"content\":\"Reply\",\"parentCommentId\":\"" + parentComment.getPublicId() + "\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(otherUserAccessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isCreated());

            List<Notification> notifications = awaitNotifications(testUser.getId(), 1);
            assertThat(notifications).hasSize(1);
            assertThat(notifications.get(0).getNotificationType()).isEqualTo(NotificationType.REPLY_RECEIVED);
        }

        @Test
        void createComment_WhenTopLevelOnPlanner_CreatesNotification() throws Exception {
            String requestBody = "{\"content\":\"Top-level comment\"}";

            mockMvc.perform(post("/api/planner/{id}/comments", publishedPlanner.id()).with(withAllowedOrigin())
                            .cookie(otherUserAccessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isCreated());

            List<Notification> notifications = awaitNotifications(testUser.getId(), 1);
            assertThat(notifications).hasSize(1);
            assertThat(notifications.get(0).getNotificationType()).isEqualTo(NotificationType.COMMENT_RECEIVED);
        }
    }

    @Nested
    class UpdateCommentTests {

        @Test
        void updateComment_WhenOwner_Returns200() throws Exception {
            PlannerComment comment = createComment(null, 0);

            String requestBody = "{\"content\":\"Updated content\"}";

            mockMvc.perform(put("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.editedAt").exists());

            // Verify content updated in database
            CommentRow updated = commentRepository.findRowById(comment.getId()).orElseThrow();
            assertThat(updated.content()).isEqualTo("Updated content");
        }

        @Test
        void updateComment_WhenNonOwner_Returns403() throws Exception {
            PlannerComment comment = createComment(null, 0);

            String requestBody = "{\"content\":\"Hacked content\"}";

            mockMvc.perform(put("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(otherUserAccessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isForbidden());
        }

        @Test
        void updateComment_WhenOwner_PersistsContent() throws Exception {
            PlannerComment comment = createComment(null, 0);

            String requestBody = "{\"content\":\"Persisted update\"}";

            mockMvc.perform(put("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody))
                    .andExpect(status().isOk());

            CommentRow updated = commentRepository.findRowById(comment.getId()).orElseThrow();
            assertThat(updated.content()).isEqualTo("Persisted update");
            assertThat(updated.editedAt()).isNotNull();
        }
    }

    @Nested
    class DeleteCommentTests {

        @Test
        void deleteComment_WhenOwner_Returns204() throws Exception {
            PlannerComment comment = createComment(null, 0);

            mockMvc.perform(delete("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie()))
                    .andExpect(status().isNoContent());
        }

        @Test
        void deleteComment_WhenNonOwner_Returns403() throws Exception {
            PlannerComment comment = createComment(null, 0);

            mockMvc.perform(delete("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(otherUserAccessTokenCookie()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void deleteComment_WhenAlreadyDeletedAndByANonAuthor_Returns403AsNotTheAuthor() throws Exception {
            PlannerComment comment = createComment(null, 0);
            mockMvc.perform(delete("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie()))
                    .andExpect(status().isNoContent());

            mockMvc.perform(delete("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(otherUserAccessTokenCookie()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("COMMENT_FORBIDDEN"))
                    .andExpect(jsonPath("$.detail").value("Only the author can delete this comment"));
        }

        @Test
        void deleteComment_WhenTheAuthorDeletesAgain_Returns204AndKeepsTheFirstDeletion() throws Exception {
            PlannerComment comment = createComment(null, 0);
            mockMvc.perform(delete("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie()))
                    .andExpect(status().isNoContent());
            CommentRow deleted = commentRepository.findRowById(comment.getId()).orElseThrow();

            mockMvc.perform(delete("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie()))
                    .andExpect(status().isNoContent());

            assertThat(commentRepository.findRowById(comment.getId()).orElseThrow()).isEqualTo(deleted);
        }

    }

    @Nested
    class UpvoteTests {

        @Test
        void upvote_WhenFirstTime_CreatesVote() throws Exception {
            PlannerComment comment = createComment(null, 0);

            mockMvc.perform(post("/api/comments/{id}/upvote", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.hasUpvoted").value(true))
                    .andExpect(jsonPath("$.upvoteCount").value(1));
        }


        @Test
        void upvote_WhenAtomicCounter_IncrementsCorrectly() throws Exception {
            PlannerComment comment = createComment(null, 0);

            mockMvc.perform(post("/api/comments/{id}/upvote", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie()))
                    .andExpect(status().isOk());

            CommentRow updated = commentRepository.findRowById(comment.getId()).orElseThrow();
            assertThat(updated.upvoteCount()).isEqualTo(1);
        }

        @Test
        void upvote_WhenUnauthenticated_Returns401() throws Exception {
            PlannerComment comment = createComment(null, 0);

            mockMvc.perform(post("/api/comments/{id}/upvote", comment.getPublicId()).with(withAllowedOrigin()))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void upvote_WhenSuccess_ReturnsUpdatedStatus() throws Exception {
            PlannerComment comment = createComment(null, 0);

            mockMvc.perform(post("/api/comments/{id}/upvote", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(accessTokenCookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.commentId").value(comment.getPublicId().toString()))
                    .andExpect(jsonPath("$.upvoteCount").value(1))
                    .andExpect(jsonPath("$.hasUpvoted").value(true));
        }
    }

    @Nested
    class ReportTests {

        private static final String REPORT_BODY = "{\"reason\":\"SPAM\"}";

        private MockHttpServletRequestBuilder report(PlannerComment comment) {
            return post("/api/comments/{id}/report", comment.getPublicId()).with(withAllowedOrigin())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(REPORT_BODY);
        }

        @Test
        void reportComment_WhenAuthenticated_Returns201AndStoresReport() throws Exception {
            PlannerComment comment = createComment(null, 0);

            AuthCookies.performAuthed(mockMvc, report(comment), otherUserAccessToken)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.createdAt").exists());

            assertThat(commentReportRepository.existsByReporterIdAndCommentId(otherUser.getId(), comment.getId()))
                    .isTrue();
        }

        @Test
        void reportComment_WhenUnauthenticated_Returns401() throws Exception {
            PlannerComment comment = createComment(null, 0);

            mockMvc.perform(report(comment))
                    .andExpect(status().isUnauthorized());

            assertThat(commentReportRepository.existsByReporterIdAndCommentId(otherUser.getId(), comment.getId()))
                    .isFalse();
        }

        @Test
        void reportComment_WhenAlreadyReported_Returns409() throws Exception {
            PlannerComment comment = createComment(null, 0);

            AuthCookies.performAuthed(mockMvc, report(comment), otherUserAccessToken)
                    .andExpect(status().isCreated());

            AuthCookies.performAuthed(mockMvc, report(comment), otherUserAccessToken)
                    .andExpect(status().isConflict());
        }

        @Test
        void reportComment_WhenCommentDeleted_Returns403() throws Exception {
            PlannerComment comment = createComment(null, 0);
            AuthCookies.performAuthed(mockMvc, delete("/api/comments/{id}", comment.getPublicId()).with(withAllowedOrigin()),
                            accessToken)
                    .andExpect(status().isNoContent());

            AuthCookies.performAuthed(mockMvc, report(comment), otherUserAccessToken)
                    .andExpect(status().isForbidden());
        }
    }

    /** Deadline for the outbox dispatch to derive what a committed event owes. */
    private static final long DERIVATION_DEADLINE_MS = 10_000L;

    private static final long DERIVATION_POLL_INTERVAL_MS = 50L;

    /**
     * The recipient's notifications, once the outbox dispatch has derived them.
     *
     * <p>The request's whole obligation is the event row it commits; the notification follows in a
     * transaction of the dispatcher's own, on another thread. The poll asserts the derivation
     * happens, never how fast.</p>
     *
     * @param userId   the recipient
     * @param expected how many notifications the derivation owes
     * @return what the recipient carries, whether or not it reached {@code expected}
     */
    private List<Notification> awaitNotifications(Long userId, int expected) {
        long deadline = System.nanoTime() + DERIVATION_DEADLINE_MS * 1_000_000L;
        List<Notification> found = notificationsOf(userId);
        while (found.size() < expected && System.nanoTime() < deadline) {
            try {
                Thread.sleep(DERIVATION_POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return found;
            }
            found = notificationsOf(userId);
        }
        return found;
    }

    private List<Notification> notificationsOf(Long userId) {
        return notificationRepository.findByUserIdAndReadAtIsNullOrderByCreatedAtDesc(
                userId, org.springframework.data.domain.PageRequest.of(0, 10)).getContent();
    }

}
