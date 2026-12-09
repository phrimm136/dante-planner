package org.danteplanner.backend.integration;

import javax.sql.DataSource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import tools.jackson.databind.ObjectMapper;

import org.danteplanner.backend.support.AccountRestrictions;
import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.StoredComments;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.entity.PlannerSubscription;
import org.danteplanner.backend.planner.entity.PlannerSubscriptionId;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.repository.PlannerSubscriptionRepository;
import org.danteplanner.backend.shared.restriction.RestrictionDutyInterceptor;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.UpsertRequests;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class RestrictionEnforcementIT extends SharedMySqlContainerSupport {

    private static final String BANNED_CODE = "USER_BANNED";
    private static final String TIMED_OUT_CODE = "USER_TIMED_OUT";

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
    private PlannerSubscriptionRepository subscriptionRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Autowired
    private RestrictionDutyInterceptor restrictionDutyInterceptor;

    @Autowired
    private AccountLocks accountLocks;

    @Autowired
    private RestrictionCheck restrictionCheck;

    @Value("${planner.max-per-user}")
    private int maxPlannersPerUser;

    private User author;
    private StoredPlanner publishedPlanner;
    private PlannerComment comment;

    @BeforeEach
    void setUp() {
        author = TestDataFactory.createTestUser(userRepository, "restriction-author@example.com");
        publishedPlanner = TestDataFactory.createTestPlanner(plannerSeeds, author, true);
        comment = StoredComments.save(transactionManager, commentRepository, new JdbcTemplate(dataSource), new PlannerComment(
                publishedPlanner.id(), author.getId(), null, 0), "a comment to engage with");
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void plannerUpvote_WhenTimedOut_Returns403WithTheTimeoutCode() throws Exception {
        User reader = timedOut(reader());

        perform(post("/api/planner/md/{id}/upvote", publishedPlanner.id())
                .content("{\"voteType\":\"UP\"}"), reader)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(TIMED_OUT_CODE));
    }

    @Test
    void commentUpvote_WhenTimedOut_Returns403WithTheTimeoutCode() throws Exception {
        User reader = timedOut(reader());

        perform(post("/api/comments/{id}/upvote", comment.getPublicId()), reader)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(TIMED_OUT_CODE));
    }

    @Test
    void plannerReport_WhenTimedOut_Returns403WithTheTimeoutCode() throws Exception {
        User reader = timedOut(reader());

        perform(post("/api/planner/md/{id}/report", publishedPlanner.id()), reader)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(TIMED_OUT_CODE));
    }

    @Test
    void commentReport_WhenTimedOut_Returns403WithTheTimeoutCode() throws Exception {
        User reader = timedOut(reader());

        perform(post("/api/comments/{id}/report", comment.getPublicId())
                .content("{\"reason\":\"spam\"}"), reader)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(TIMED_OUT_CODE));
    }

    @Test
    void setSubscription_WhenRepeatedAndRemovedTwice_AnswersTheRequestedStateEachTime() throws Exception {
        User reader = reader();

        for (int repeat = 0; repeat < 2; repeat++) {
            perform(put("/api/planner/md/{id}/subscription", publishedPlanner.id()), reader)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.plannerId").value(publishedPlanner.id().toString()))
                    .andExpect(jsonPath("$.subscribed").value(true));
            assertThat(enabledOf(reader.getId(), publishedPlanner.id())).contains(true);
        }
        for (int repeat = 0; repeat < 2; repeat++) {
            perform(delete("/api/planner/md/{id}/subscription", publishedPlanner.id()), reader)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.plannerId").value(publishedPlanner.id().toString()))
                    .andExpect(jsonPath("$.subscribed").value(false));
            assertThat(enabledOf(reader.getId(), publishedPlanner.id())).contains(false);
        }
    }

    @Test
    void removeSubscription_WhenNoneExists_AnswersUnsubscribedAndWritesNoRow() throws Exception {
        User reader = reader();

        perform(delete("/api/planner/md/{id}/subscription", publishedPlanner.id()), reader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscribed").value(false));

        assertThat(enabledOf(reader.getId(), publishedPlanner.id())).isEmpty();
    }

    @Test
    void setSubscription_WhenBannedOrTimedOut_Returns403AndWritesNoRow() throws Exception {
        User banned = banned(reader());
        User timedOut = timedOut(reader());

        perform(put("/api/planner/md/{id}/subscription", publishedPlanner.id()), banned)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(BANNED_CODE));
        perform(put("/api/planner/md/{id}/subscription", publishedPlanner.id()), timedOut)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(TIMED_OUT_CODE));

        assertThat(enabledOf(banned.getId(), publishedPlanner.id())).isEmpty();
        assertThat(enabledOf(timedOut.getId(), publishedPlanner.id())).isEmpty();
    }

    @Test
    void removeSubscription_WhenSubscribedAndBanned_Returns200AndTurnsTheSubscriptionOff() throws Exception {
        User reader = reader();
        perform(put("/api/planner/md/{id}/subscription", publishedPlanner.id()), reader)
                .andExpect(status().isOk());
        banned(reader);

        perform(delete("/api/planner/md/{id}/subscription", publishedPlanner.id()), reader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscribed").value(false));

        assertThat(enabledOf(reader.getId(), publishedPlanner.id())).contains(false);
    }

    @Test
    void setSubscription_WhenThePlannerIsMissingOrUnpublished_Returns404AndWritesNoRow() throws Exception {
        User reader = reader();
        UUID unpublished = TestDataFactory.createTestPlanner(plannerSeeds, author, false).id();

        for (UUID id : List.of(UUID.randomUUID(), unpublished)) {
            for (MockHttpServletRequestBuilder request : List.of(put("/api/planner/md/{id}/subscription", id))) {
                perform(request, reader)
                        .andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.code").value("PLANNER_NOT_FOUND"));
            }
            assertThat(enabledOf(reader.getId(), id)).isEmpty();
        }
    }

    @Test
    void removeSubscription_WhenThePlannerWasWithdrawn_Returns200AndTurnsTheSubscriptionOff() throws Exception {
        User reader = reader();
        perform(put("/api/planner/md/{id}/subscription", publishedPlanner.id()), reader)
                .andExpect(status().isOk());
        perform(post("/api/planner/md/{id}/unpublish", publishedPlanner.id()), author)
                .andExpect(status().isOk());

        perform(delete("/api/planner/md/{id}/subscription", publishedPlanner.id()), reader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscribed").value(false));

        assertThat(enabledOf(reader.getId(), publishedPlanner.id())).contains(false);
    }

    @Test
    void removeSubscription_WhenThePlannerDoesNotExist_AnswersUnsubscribed() throws Exception {
        User reader = reader();
        UUID missing = UUID.randomUUID();

        perform(delete("/api/planner/md/{id}/subscription", missing), reader)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscribed").value(false));

        assertThat(enabledOf(reader.getId(), missing)).isEmpty();
    }

    @Test
    void subscriptionRequests_WhenSentByAGuest_Return401() throws Exception {
        for (MockHttpServletRequestBuilder request : subscriptionRequests(publishedPlanner.id())) {
            mockMvc.perform(request.with(withAllowedOrigin())).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void subscriptionRequests_WhenSentWithoutAnOrigin_Return403AndWriteNoRow() throws Exception {
        User reader = reader();
        for (MockHttpServletRequestBuilder request : subscriptionRequests(publishedPlanner.id())) {
            mockMvc.perform(request.cookie(AuthCookies.accessToken(
                            TestDataFactory.generateAccessToken(jwtTokenService, reader))))
                    .andExpect(status().isForbidden());
        }
        assertThat(enabledOf(reader.getId(), publishedPlanner.id())).isEmpty();
    }

    private static List<MockHttpServletRequestBuilder> subscriptionRequests(UUID id) {
        return List.of(put("/api/planner/md/{id}/subscription", id), delete("/api/planner/md/{id}/subscription", id));
    }

    @Test
    void reply_WhenTimedOut_Returns403WithTheTimeoutCode() throws Exception {
        User reader = timedOut(reader());

        perform(post("/api/comments/{id}/replies", comment.getPublicId())
                .content("{\"content\":\"a reply\"}"), reader)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(TIMED_OUT_CODE));
    }

    @Test
    void createPrivatePlanner_WhenBanned_Succeeds() throws Exception {
        User owner = banned(reader());
        UUID plannerId = UUID.randomUUID();

        perform(put("/api/planner/md/{id}", plannerId)
                .content(json(UpsertRequests.draft().id(plannerId.toString()).status(null).build())), owner)
                .andExpect(status().isCreated());
    }

    @Test
    void deleteOwnPlanner_WhenBanned_Succeeds() throws Exception {
        User owner = reader();
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
        banned(owner);

        perform(delete("/api/planner/md/{id}", planner.id()), owner)
                .andExpect(status().isNoContent());
    }

    @Test
    void deleteOwnComment_WhenBanned_Succeeds() throws Exception {
        User reader = reader();
        PlannerComment own = StoredComments.save(transactionManager, commentRepository, new JdbcTemplate(dataSource), new PlannerComment(
                publishedPlanner.id(), reader.getId(), null, 0), "my own words");
        banned(reader);

        perform(delete("/api/comments/{id}", own.getPublicId()), reader)
                .andExpect(status().isNoContent());
    }

    @Test
    void unpublishOwnPlanner_WhenBanned_Succeeds() throws Exception {
        User owner = reader();
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
        banned(owner);

        perform(post("/api/planner/md/{id}/unpublish", planner.id()), owner)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.published").value(false));
    }

    @Test
    void updateSettings_WhenBanned_Succeeds() throws Exception {
        User reader = banned(reader());

        perform(put("/api/user/settings").content("{\"notifyComments\":true}"), reader)
                .andExpect(status().isOk());
    }

    @Test
    void markAllNotificationsRead_WhenBanned_Succeeds() throws Exception {
        User reader = banned(reader());

        perform(post("/api/notifications/mark-all-read"), reader)
                .andExpect(status().isOk());
    }

    @Test
    void deleteOwnAccount_WhenBanned_Succeeds() throws Exception {
        User reader = banned(reader());

        perform(delete("/api/user/me"), reader)
                .andExpect(status().is2xxSuccessful());
    }

    @Test
    void changeEpithet_WhenBanned_Succeeds() throws Exception {
        User reader = banned(reader());

        perform(put("/api/user/me/username-epithet").content("{\"epithet\":\"NAIVE\"}"), reader)
                .andExpect(status().isOk());
    }

    @Test
    void upsertPublishedPlanner_WhenBannedWithAStaleSyncVersion_Returns403NotTheConflict() throws Exception {
        User owner = reader();
        StoredPlanner planner = TestDataFactory.planner(owner).published(true).syncVersion(3L).save(plannerSeeds);
        String stale = json(UpsertRequests.resending(planner).title("Renamed").syncVersion(1L).build());

        perform(put("/api/planner/md/{id}", planner.id()).content(stale), owner)
                .andExpect(status().isConflict());
        banned(owner);

        perform(put("/api/planner/md/{id}", planner.id()).content(stale), owner)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(BANNED_CODE));
    }

    @Test
    void publishWithContent_WhenBannedWithAStaleSyncVersion_Returns403NotTheConflict() throws Exception {
        User owner = reader();
        StoredPlanner draft = TestDataFactory.planner(owner).published(false).syncVersion(3L).save(plannerSeeds);
        String stale = json(UpsertRequests.resending(draft).title("Renamed").syncVersion(1L).build());

        perform(post("/api/planner/md/{id}/publish", draft.id()).content(stale), owner)
                .andExpect(status().isConflict());
        banned(owner);

        perform(post("/api/planner/md/{id}/publish", draft.id()).content(stale), owner)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(BANNED_CODE));
    }

    @Test
    void publishWithContent_WhenTimedOutWithAStaleSyncVersion_Returns403WithTheTimeoutCode() throws Exception {
        User owner = reader();
        StoredPlanner draft = TestDataFactory.planner(owner).published(false).syncVersion(3L).save(plannerSeeds);
        timedOut(owner);

        perform(post("/api/planner/md/{id}/publish", draft.id())
                .content(json(UpsertRequests.resending(draft).title("Renamed").syncVersion(1L).build())), owner)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(TIMED_OUT_CODE));
    }

    @Test
    void publishWithContent_WhenBannedWithAnInvalidCategory_Returns403NotTheValidationError() throws Exception {
        User owner = reader();
        StoredPlanner draft = TestDataFactory.createTestPlanner(plannerSeeds, owner, false);
        String invalid = json(UpsertRequests.resending(draft).category("INVALID_CATEGORY").build());

        perform(post("/api/planner/md/{id}/publish", draft.id()).content(invalid), owner)
                .andExpect(status().isBadRequest());
        banned(owner);

        perform(post("/api/planner/md/{id}/publish", draft.id()).content(invalid), owner)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(BANNED_CODE));
    }

    @Test
    void publishWithContent_WhenBannedWithANewIdOverThePlannerLimit_Returns403NotTheLimitRefusal() throws Exception {
        User owner = reader();
        for (int planner = 0; planner < maxPlannersPerUser; planner++) {
            TestDataFactory.createTestPlanner(plannerSeeds, owner, false);
        }
        UUID fresh = UUID.randomUUID();
        String content = json(UpsertRequests.draft().id(fresh.toString()).status(null).build());

        perform(post("/api/planner/md/{id}/publish", fresh).content(content), owner)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PLANNER_LIMIT_EXCEEDED"));
        banned(owner);

        perform(post("/api/planner/md/{id}/publish", fresh).content(content), owner)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(BANNED_CODE));
    }

    @Test
    void publishWithContent_WhenBannedOnAnotherOwnersPlanner_Returns403WithTheBanCode() throws Exception {
        User other = banned(reader());

        perform(post("/api/planner/md/{id}/publish", publishedPlanner.id())
                .content(json(UpsertRequests.resending(publishedPlanner).build())), other)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(BANNED_CODE));
    }

    @Test
    void upsertPrivatePlanner_WhenBanned_Saves() throws Exception {
        User owner = reader();
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, false);
        banned(owner);

        perform(put("/api/planner/md/{id}", planner.id())
                .content(json(UpsertRequests.resending(planner).title("Renamed").build())), owner)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Renamed"));
    }

    @Test
    void restrictedByStateRequest_WhenItCommitsWithoutADecision_ThrowsAndRollsBack() {
        User reader = reader();

        Throwable undecided = withinRequest("upsertPlanner", reader, () -> new TransactionTemplate(
                transactionManager).executeWithoutResult(status -> subscribe(reader.getId(), publishedPlanner.id())));

        assertThat(undecided)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PlannerCommandController.upsertPlanner is @RestrictedByState");
        assertThat(enabledOf(reader.getId(), publishedPlanner.id()))
                .isEmpty();
    }

    @Test
    void restrictedRequest_WhenItsFirstTransactionClearedTheMember_CommitsASecondWriteWithoutAnotherClearance() {
        User reader = reader();
        StoredPlanner second = TestDataFactory.createTestPlanner(plannerSeeds, author, true);
        TransactionTemplate writes = readCommitted();

        Throwable failure = withinRequest("createComment", reader, () -> {
            writes.executeWithoutResult(status -> {
                UnrestrictedMember _ = restrictionCheck.clear(accountLocks.hold(reader.getId()));
                subscribe(reader.getId(), publishedPlanner.id());
            });
            writes.executeWithoutResult(status -> subscribe(reader.getId(), second.id()));
        });

        assertThat(failure).isNull();
        assertThat(enabledOf(reader.getId(), second.id())).isPresent();
    }

    @Test
    void restrictedRequest_WhenItCommitsAWriteWithoutClearingItsMember_ThrowsRollsBackAndUnbindsIt() {
        User reader = reader();

        Throwable uncleared = withinRequest("createComment", reader, () -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> subscribe(reader.getId(), publishedPlanner.id())));

        assertThat(uncleared)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CommentController.createComment is @Restricted")
                .hasMessageContaining("member " + reader.getId());
        assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isFalse();
        assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty();
        assertThat(enabledOf(reader.getId(), publishedPlanner.id())).isEmpty();
    }

    @Test
    void restrictedRequest_WhenItClearsAnotherMember_ThrowsAtCommit() {
        User reader = reader();

        Throwable uncleared = withinRequest("createComment", reader, () -> readCommitted().executeWithoutResult(status -> {
            UnrestrictedMember _ = restrictionCheck.clear(accountLocks.hold(author.getId()));
            subscribe(reader.getId(), publishedPlanner.id());
        }));

        assertThat(uncleared)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CommentController.createComment is @Restricted");
        assertThat(enabledOf(reader.getId(), publishedPlanner.id())).isEmpty();
    }

    @Test
    void commentRoutes_WhenSentByABannedUser_Return403WithTheBanCodeAndWriteNothing() throws Exception {
        User reader = reader();
        PlannerComment own = StoredComments.save(transactionManager, commentRepository, new JdbcTemplate(dataSource), new PlannerComment(
                publishedPlanner.id(), reader.getId(), null, 0), "written before the ban");
        banned(reader);

        List<MockHttpServletRequestBuilder> requests = List.of(
                post("/api/planner/{id}/comments", publishedPlanner.id()).content("{\"content\":\"a comment\"}"),
                post("/api/comments/{id}/replies", comment.getPublicId()).content("{\"content\":\"a reply\"}"),
                put("/api/comments/{id}", own.getPublicId()).content("{\"content\":\"edited\"}"),
                post("/api/comments/{id}/upvote", comment.getPublicId()),
                post("/api/comments/{id}/report", comment.getPublicId()).content("{\"reason\":\"spam\"}"),
                post("/api/planner/md/{id}/report", publishedPlanner.id()));
        for (MockHttpServletRequestBuilder request : requests) {
            perform(request, reader)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(BANNED_CODE));
        }

        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM planner_comments WHERE user_id = ?",
                Integer.class, reader.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT content FROM planner_comment_content WHERE comment_id = ?",
                String.class, own.getId())).isEqualTo("written before the ban");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM planner_comment_votes WHERE user_id = ?",
                Integer.class, reader.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM planner_comment_reports WHERE reporter_id = ?",
                Integer.class, reader.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM planner_reports WHERE user_id = ?",
                Integer.class, reader.getId())).isZero();
    }

    private TransactionTemplate readCommitted() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    private User reader() {
        return TestDataFactory.createTestUser(userRepository, "restriction-reader@example.com");
    }

    private User timedOut(User user) {
        AccountRestrictions.timeOut(new JdbcTemplate(dataSource), user, Instant.now().plus(Duration.ofHours(1)));
        return user;
    }

    private User banned(User user) {
        AccountRestrictions.ban(new JdbcTemplate(dataSource), user, Instant.now(), null);
        return user;
    }

    private String json(Object body) throws Exception {
        return objectMapper.writeValueAsString(body);
    }

    private Throwable withinRequest(String handlerName, User principal, Runnable body) {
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
            body.run();
            return null;
        } catch (RuntimeException failure) {
            return failure;
        } finally {
            RequestContextHolder.setRequestAttributes(previousRequest);
            SecurityContextHolder.setContext(previousSecurity);
        }
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, User principal) throws Exception {
        return mockMvc.perform(request.with(withAllowedOrigin())
                .cookie(cookieOf(principal))
                .contentType(MediaType.APPLICATION_JSON));
    }

    private void subscribe(Long userId, UUID plannerId) {
        new JdbcTemplate(dataSource).update("INSERT IGNORE INTO planner_subscriptions (user_id, planner_id, enabled,"
                + " created_at) VALUES (?, UUID_TO_BIN(?), TRUE, CURRENT_TIMESTAMP(6))", userId, plannerId.toString());
    }

    private Optional<Boolean> enabledOf(Long userId, UUID plannerId) {
        return subscriptionRepository.findById(new PlannerSubscriptionId(userId, plannerId))
                .map(PlannerSubscription::isEnabled);
    }

    private Cookie cookieOf(User principal) {
        return AuthCookies.accessToken(TestDataFactory.generateAccessToken(jwtTokenService, principal));
    }
}
