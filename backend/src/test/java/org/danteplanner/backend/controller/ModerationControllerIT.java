package org.danteplanner.backend.controller;

import javax.sql.DataSource;

import jakarta.servlet.http.Cookie;
import org.danteplanner.backend.support.AccountRestrictions;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.StoredComments;
import org.danteplanner.backend.integration.SharedMySqlContainerSupport;
import org.junit.jupiter.api.Tag;
import static org.hamcrest.Matchers.hasItem;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;

/**
 * Tier-2 wire-contract tests for {@link ModerationController}.
 *
 * <p>Pins the JSON request/response shape of every moderation endpoint (field names +
 * representative values) plus the authorization boundary (NORMAL user &rarr; 403,
 * unauthenticated &rarr; 401).</p>
 *
 * <p>Privacy convention (enforced here): moderation responses carrying user identity expose
 * {@code usernameSuffix} and never a raw numeric {@code userId}.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class ModerationControllerIT extends SharedMySqlContainerSupport {

    private static final String MINE =
            "$[?(@.reason == 'Spam behaviour in comments')]";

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
    private PlannerCommentRepository plannerCommentRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    private User regularUser;
    private User adminUser;
    private User moderatorUser;
    private StoredPlanner testPlanner;
    private String regularUserToken;
    private String adminToken;
    private String moderatorToken;

    @BeforeEach
    void setUp() {

        regularUser = TestDataFactory.createTestUser(userRepository, "user@example.com");
        adminUser = TestDataFactory.createAdmin(userRepository, "admin@example.com");
        moderatorUser = TestDataFactory.createModerator(userRepository, "mod@example.com");

        testPlanner = TestDataFactory.createTestPlanner(plannerSeeds, regularUser, true);

        regularUserToken = TestDataFactory.generateAccessToken(jwtTokenService, regularUser);
        adminToken = TestDataFactory.generateAccessToken(jwtTokenService, adminUser);
        moderatorToken = TestDataFactory.generateAccessToken(jwtTokenService, moderatorUser);
    }

    private Cookie adminCookie() {
        return AuthCookies.accessToken(adminToken);
    }

    private Cookie moderatorCookie() {
        return AuthCookies.accessToken(moderatorToken);
    }

    private Cookie regularUserCookie() {
        return AuthCookies.accessToken(regularUserToken);
    }

    private void timeoutRegularUser() throws Exception {
        mockMvc.perform(post("/api/moderation/user/{suffix}/timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                        .cookie(moderatorCookie())
                        .contentType(APPLICATION_JSON)
                        .content("{\"durationMinutes\":60,\"reason\":\"Spam behaviour in comments\"}"))
                .andExpect(status().isOk());
    }

    @Nested
    class TimeoutUserTests {

        @Test
        void timeoutUser_WhenModerator_Returns200WithTimeoutShape() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"durationMinutes\":120,\"reason\":\"Repeated harassment reports\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.usernameSuffix").value(regularUser.getUsernameSuffix()))
                    .andExpect(jsonPath("$.timeoutUntil").exists())
                    .andExpect(jsonPath("$.message").value("User timed out successfully"))
                    .andExpect(jsonPath("$.userId").doesNotExist());
        }

        @Test
        void timeoutUser_WhenDurationZero_Returns400ValidationError() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"durationMinutes\":0,\"reason\":\"Repeated harassment reports\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }

        @Test
        void timeoutUser_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(regularUserCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"durationMinutes\":120,\"reason\":\"Repeated harassment reports\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void timeoutUser_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content("{\"durationMinutes\":120,\"reason\":\"Repeated harassment reports\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    /**
     * A restriction on the actor is not carried by the access token, and banning invalidates no
     * token, so the privileged prefixes re-read the actor's stored role and restriction on every
     * request rather than trusting the role claim the token still carries.
     */
    @Nested
    class RestrictedActorTests {

        @Test
        void timeoutUser_WhenActorBanned_Returns403() throws Exception {
            AccountRestrictions.ban(new JdbcTemplate(dataSource), moderatorUser, Instant.now(), adminUser.getId());

            mockMvc.perform(post("/api/moderation/user/{suffix}/timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"durationMinutes\":120,\"reason\":\"Repeated harassment reports\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void timeoutUser_WhenActorTimedOut_Returns403() throws Exception {
            AccountRestrictions.timeOut(new JdbcTemplate(dataSource), moderatorUser, Instant.now().plus(1, ChronoUnit.HOURS));

            mockMvc.perform(post("/api/moderation/user/{suffix}/timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"durationMinutes\":120,\"reason\":\"Repeated harassment reports\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void removeTimeout_WhenActorBanned_Returns403() throws Exception {
            timeoutRegularUser();
            AccountRestrictions.ban(new JdbcTemplate(dataSource), moderatorUser, Instant.now(), adminUser.getId());

            mockMvc.perform(post("/api/moderation/user/{suffix}/clear-timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Timeout served, appeal accepted\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    class RemoveTimeoutTests {

        @Test
        void removeTimeout_WhenModerator_Returns200WithTimeoutShape() throws Exception {
            timeoutRegularUser();

            mockMvc.perform(post("/api/moderation/user/{suffix}/clear-timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Timeout served, appeal accepted\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.usernameSuffix").value(regularUser.getUsernameSuffix()))
                    .andExpect(jsonPath("$.message").value("Timeout removed successfully"))
                    .andExpect(jsonPath("$.userId").doesNotExist());
        }

        @Test
        void removeTimeout_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/clear-timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(regularUserCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Timeout served, appeal accepted\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void removeTimeout_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/clear-timeout", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Timeout served, appeal accepted\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class UnpublishPlannerTests {

        @Test
        void unpublishPlanner_WhenModerator_Returns200WithPlannerShape() throws Exception {
            mockMvc.perform(put("/api/moderation/planner/{id}/unpublish", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(moderatorCookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.plannerId").value(testPlanner.id().toString()))
                    .andExpect(jsonPath("$.message").value("Planner unpublished successfully"));
        }

        @Test
        void unpublishPlanner_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(put("/api/moderation/planner/{id}/unpublish", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(regularUserCookie()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void unpublishPlanner_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(put("/api/moderation/planner/{id}/unpublish", testPlanner.id()).with(withAllowedOrigin()))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class BanUserTests {

        @Test
        void banUser_WhenAdmin_Returns200WithBanShape() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/ban", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Ban evasion and repeated violations\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.banned").value(true))
                    .andExpect(jsonPath("$.message").value("User banned successfully"));
        }

        /**
         * A moderator clears the endpoint's role check and is refused by the service instead, so
         * this is the arm that pins the authorization failure's rendered body — status, code, and
         * the message the actor is shown.
         */
        @Test
        void banUser_WhenModerator_Returns403WithForbiddenBody() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/ban", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Ban evasion and repeated violations\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                    .andExpect(jsonPath("$.message").value("Only administrators can ban users"));
        }

        @Test
        void banUser_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/ban", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(regularUserCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Ban evasion and repeated violations\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void banUser_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/ban", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Ban evasion and repeated violations\"}"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void banUser_WhenTheReasonIsBlank_IsRefused() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/ban", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"   \"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

            assertThat(new JdbcTemplate(dataSource).queryForObject(
                    "SELECT COUNT(*) FROM moderation_actions WHERE target_uuid = ?",
                    Integer.class, regularUser.getPublicId().toString())).isZero();
        }
    }

    @Nested
    class UnbanUserTests {

        @Test
        void unbanUser_WhenAdmin_Returns200WithBanShape() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/unban", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Appeal upheld, ban lifted\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.banned").value(false))
                    .andExpect(jsonPath("$.message").value("User unbanned successfully"));
        }

        @Test
        void unbanUser_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/unban", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .cookie(regularUserCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Appeal upheld, ban lifted\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void unbanUser_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(post("/api/moderation/user/{suffix}/unban", regularUser.getUsernameSuffix()).with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Appeal upheld, ban lifted\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class GetAllUsersTests {

        @Test
        void getAllUsers_WhenModerator_Returns200WithUserShape() throws Exception {
            // Selected by this test's own user: index 0 belongs to whoever the roster sorted
            // first, which is any concurrently running class. The restriction flags read as
            // values rather than existence because they are false for an unrestricted user, and
            // exists() rejects a null. The two timestamps are absent for such a user.
            String mine = "$[?(@.usernameSuffix == '" + regularUser.getUsernameSuffix() + "')]";

            mockMvc.perform(get("/api/moderation/users")
                            .cookie(moderatorCookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$").isArray())
                    .andExpect(jsonPath(mine + ".usernameEpithet")
                            .value(hasItem(regularUser.getUsernameEpithet())))
                    .andExpect(jsonPath(mine + ".role").value(hasItem("NORMAL")))
                    .andExpect(jsonPath(mine + ".isBanned").value(hasItem(false)))
                    .andExpect(jsonPath(mine + ".isTimedOut").value(hasItem(false)))
                    .andExpect(jsonPath(mine + ".bannedAt").doesNotExist())
                    .andExpect(jsonPath(mine + ".timeoutUntil").doesNotExist())
                    .andExpect(jsonPath(mine + ".email").doesNotExist())
                    .andExpect(jsonPath(mine + ".userId").doesNotExist())
                    .andExpect(jsonPath(mine + ".id").doesNotExist());
        }

        @Test
        void getAllUsers_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(get("/api/moderation/users")
                            .cookie(regularUserCookie()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void getAllUsers_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(get("/api/moderation/users"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class GetTimedOutUsersTests {

        @Test
        void getTimedOutUsers_WhenModerator_Returns200WithTimeoutShape() throws Exception {
            timeoutRegularUser();

            mockMvc.perform(get("/api/moderation/users/timed-out")
                            .cookie(moderatorCookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$").isArray())
                    // The endpoint answers with every timed-out user, so index 0 is whichever
                    // one sorted first, not necessarily this test's.
                    .andExpect(jsonPath("$[*].usernameSuffix", hasItem(regularUser.getUsernameSuffix())))
                    .andExpect(jsonPath("$[*].timeoutUntil").exists())
                    .andExpect(jsonPath("$[*].userId").doesNotExist());
        }

        @Test
        void getTimedOutUsers_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(get("/api/moderation/users/timed-out")
                            .cookie(regularUserCookie()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void getTimedOutUsers_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(get("/api/moderation/users/timed-out"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class GetModerationActionsTests {

        @Test
        void getModerationActions_WhenModerator_Returns200WithActionShape() throws Exception {
            timeoutRegularUser();

            mockMvc.perform(get("/api/moderation/actions")
                            .cookie(moderatorCookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$").isArray())
                    // Selected by this test's own reason: index 0 belongs to whoever the table
                    // sorted first, which is any concurrently running class.
                    .andExpect(jsonPath(MINE + ".actionType").value(hasItem("TIMEOUT")))
                    .andExpect(jsonPath(MINE + ".targetType").value(hasItem("USER")))
                    .andExpect(jsonPath(MINE + ".targetUuid").exists())
                    .andExpect(jsonPath(MINE + ".durationMinutes").value(hasItem(60)))
                    .andExpect(jsonPath(MINE + ".createdAt").exists())
                    .andExpect(jsonPath(MINE + ".actorUsernameEpithet")
                            .value(hasItem(moderatorUser.getUsernameEpithet())))
                    .andExpect(jsonPath(MINE + ".actorUsernameSuffix")
                            .value(hasItem(moderatorUser.getUsernameSuffix())))
                    .andExpect(jsonPath(MINE + ".actorId").doesNotExist());
        }

        @Test
        void getModerationActions_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(get("/api/moderation/actions")
                            .cookie(regularUserCookie()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void getModerationActions_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(get("/api/moderation/actions"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class TakedownPlannerTests {

        @Test
        void takedownPlanner_WhenModerator_Returns200WithPlannerShape() throws Exception {
            mockMvc.perform(post("/api/moderation/planner/{id}/takedown", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Content violates community guidelines\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.plannerId").value(testPlanner.id().toString()))
                    .andExpect(jsonPath("$.message").value("Planner taken down successfully"));
        }

        @Test
        void takedownPlanner_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(post("/api/moderation/planner/{id}/takedown", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(regularUserCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Content violates community guidelines\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void takedownPlanner_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(post("/api/moderation/planner/{id}/takedown", testPlanner.id()).with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Content violates community guidelines\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class RepeatedPlannerModerationTests {

        private static final String TAKEDOWN_REASON = "{\"reason\":\"Content violates community guidelines\"}";

        private static final String HIDE_REASON = "{\"reason\":\"Low effort planner\"}";

        private String answered(MockHttpServletRequestBuilder request) throws Exception {
            return mockMvc.perform(request.with(withAllowedOrigin()).cookie(moderatorCookie()))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
        }

        private MockHttpServletRequestBuilder takedown() {
            return post("/api/moderation/planner/{id}/takedown", testPlanner.id())
                    .contentType(APPLICATION_JSON)
                    .content(TAKEDOWN_REASON);
        }

        private MockHttpServletRequestBuilder hide(String body) {
            return post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id())
                    .contentType(APPLICATION_JSON)
                    .content(body);
        }

        private MockHttpServletRequestBuilder unhide() {
            return post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id());
        }

        private int audits(String actionType) {
            return new JdbcTemplate(dataSource).queryForObject(
                    "SELECT COUNT(*) FROM moderation_actions WHERE target_uuid = ? AND action_type = ?",
                    Integer.class, testPlanner.id().toString(), actionType);
        }

        @Test
        void takedownPlanner_WhenRepeated_AnswersTheSameBodyAndAuditsOnce() throws Exception {
            String first = answered(takedown());

            assertThat(answered(takedown())).isEqualTo(first);
            assertThat(audits("DELETE_PLANNER")).isOne();
        }

        @Test
        void unpublishPlanner_WhenRepeated_AnswersTheSameBodyAndAuditsOnce() throws Exception {
            String first = answered(put("/api/moderation/planner/{id}/unpublish", testPlanner.id()));

            assertThat(answered(put("/api/moderation/planner/{id}/unpublish", testPlanner.id()))).isEqualTo(first);
            assertThat(audits("UNPUBLISH_PLANNER")).isOne();
        }

        @Test
        void hideFromRecommended_WhenRepeated_AnswersTheSameBodyAndAuditsOnce() throws Exception {
            String first = answered(hide(HIDE_REASON));

            assertThat(answered(hide(HIDE_REASON))).isEqualTo(first);
            assertThat(audits("HIDE_FROM_RECOMMENDED")).isOne();
        }

        @Test
        void hideFromRecommended_WhenRepeatedWithAnotherReason_KeepsTheFirstReasonAndAuditsOnce() throws Exception {
            String first = answered(hide(HIDE_REASON));

            assertThat(answered(hide("{\"reason\":\"A different reason\"}"))).isEqualTo(first);
            assertThat(audits("HIDE_FROM_RECOMMENDED")).isOne();
            assertThat(new JdbcTemplate(dataSource).queryForObject(
                    "SELECT hidden_reason FROM planner_moderation WHERE planner_id = UUID_TO_BIN(?)",
                    String.class, testPlanner.id().toString())).isEqualTo("Low effort planner");
        }

        @Test
        void unhideFromRecommended_WhenRepeated_AnswersTheSameBodyAndAuditsOnce() throws Exception {
            answered(hide(HIDE_REASON));
            String first = answered(unhide());

            assertThat(answered(unhide())).isEqualTo(first);
            assertThat(audits("UNHIDE_FROM_RECOMMENDED")).isOne();
        }
    }

    @Nested
    class AlreadyLiftedRestrictionTests {

        private static final String LIFT_REASON = "{\"reason\":\"Appeal upheld, restriction lifted\"}";

        private String answered(String action, Cookie actor) throws Exception {
            return mockMvc.perform(post("/api/moderation/user/{suffix}/" + action, regularUser.getUsernameSuffix())
                            .with(withAllowedOrigin())
                            .cookie(actor)
                            .contentType(APPLICATION_JSON)
                            .content(LIFT_REASON))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
        }

        private int audits(String actionType) {
            return new JdbcTemplate(dataSource).queryForObject(
                    "SELECT COUNT(*) FROM moderation_actions WHERE target_uuid = ? AND action_type = ?",
                    Integer.class, regularUser.getPublicId().toString(), actionType);
        }

        private int events() {
            return new JdbcTemplate(dataSource).queryForObject(
                    "SELECT COUNT(*) FROM domain_events WHERE aggregate_id = UUID_TO_BIN(?)",
                    Integer.class, regularUser.getPublicId().toString());
        }

        @Test
        void unbanUser_WhenTheUserWasNeverBanned_AnswersTheUnbanBodyAndAuditsNothing() throws Exception {
            String unchanged = answered("unban", adminCookie());

            assertThat(audits("UNBAN")).isZero();
            assertThat(events()).isZero();

            answered("ban", adminCookie());
            assertThat(answered("unban", adminCookie())).isEqualTo(unchanged);
            assertThat(audits("UNBAN")).isOne();
        }

        @Test
        void removeTimeout_WhenTheUserWasNeverTimedOut_AnswersTheClearBodyAndAuditsNothing() throws Exception {
            String unchanged = answered("clear-timeout", moderatorCookie());

            assertThat(audits("CLEAR_TIMEOUT")).isZero();
            assertThat(events()).isZero();

            timeoutRegularUser();
            assertThat(answered("clear-timeout", moderatorCookie())).isEqualTo(unchanged);
            assertThat(audits("CLEAR_TIMEOUT")).isOne();
        }
    }

    @Nested
    class DeleteCommentTests {

        private PlannerComment createComment() {
            PlannerComment comment = new PlannerComment(
                    testPlanner.id(), regularUser.getId(), null, 0);
            return StoredComments.save(transactionManager, plannerCommentRepository, new JdbcTemplate(dataSource), comment,
                    "A comment to be moderated");
        }

        @Test
        void deleteComment_WhenModerator_Returns204() throws Exception {
            PlannerComment comment = createComment();

            mockMvc.perform(post("/api/moderation/comments/{publicId}/delete", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Off-topic and abusive comment\"}"))
                    .andExpect(status().isNoContent());
        }

        @Test
        void deleteComment_WhenNormalUser_Returns403() throws Exception {
            PlannerComment comment = createComment();

            mockMvc.perform(post("/api/moderation/comments/{publicId}/delete", comment.getPublicId()).with(withAllowedOrigin())
                            .cookie(regularUserCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Off-topic and abusive comment\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void deleteComment_WhenUnauthenticated_Returns401() throws Exception {
            PlannerComment comment = createComment();

            mockMvc.perform(post("/api/moderation/comments/{publicId}/delete", comment.getPublicId()).with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Off-topic and abusive comment\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }
}
