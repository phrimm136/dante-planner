package org.danteplanner.backend.moderation;

import org.danteplanner.backend.support.AccountRestrictions;
import org.danteplanner.backend.moderation.api.Listing;
import org.danteplanner.backend.planner.entity.Takedown;
import javax.sql.DataSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.StoredComments;
import org.danteplanner.backend.moderation.api.PlannerModerationTarget;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.integration.SharedMySqlContainerSupport;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.AccountRows;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A moderator restricted after their token was issued still carries the MODERATOR role claim, so
 * the refusal can only come from re-reading the actor's row.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class RestrictedModeratorAuthorityIT extends SharedMySqlContainerSupport {

    private static final String REASON = "{\"reason\":\"Content violates community guidelines\"}";

    private static final String BAN = "UPDATE users SET banned_at = CURRENT_TIMESTAMP(6), banned_by = ? WHERE id = ?";

    private static final String TIME_OUT = "UPDATE users SET timeout_until = ? WHERE id = ?";

    private static final String DEACTIVATE = "UPDATE users SET deleted_at = CURRENT_TIMESTAMP(6),"
            + " permanent_delete_scheduled_at = ? WHERE id = ?";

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
    private PlannerRepository plannerRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerCommentRepository plannerCommentRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PlannerModerationTarget plannerTarget;

    private User owner;
    private User moderator;
    private User admin;
    private StoredPlanner planner;
    private Cookie moderatorCookie;
    private Cookie adminCookie;

    @BeforeEach
    void setUp() {
        owner = TestDataFactory.createTestUser(userRepository, "owner@example.com");
        moderator = TestDataFactory.createModerator(userRepository, "mod@example.com");
        admin = TestDataFactory.createAdmin(userRepository, "admin@example.com");
        planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
        moderatorCookie = AuthCookies.accessToken(TestDataFactory.generateAccessToken(jwtTokenService, moderator));
        adminCookie = AuthCookies.accessToken(TestDataFactory.generateAccessToken(jwtTokenService, admin));
    }

    private void ban(User actor) {
        AccountRestrictions.ban(new JdbcTemplate(dataSource), actor, Instant.now(), admin.getId());
    }

    private void timeOut(User actor) {
        AccountRestrictions.timeOut(new JdbcTemplate(dataSource), actor, Instant.now().plus(1, ChronoUnit.HOURS));
    }

    private StoredPlanner reloaded() {
        return plannerRepository.findAggregate(planner.id()).orElseThrow();
    }

    @Test
    void takedownPlanner_WhenActorBanned_Returns403AndPlannerStaysPublished() throws Exception {
        ban(moderator);

        mockMvc.perform(post("/api/moderation/planner/{id}/takedown", planner.id()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));

        assertThat(reloaded().takedown()).isEqualTo(new Takedown.Clear());
        assertThat(reloaded().publication().isPublished()).isTrue();
    }

    @Test
    void takedownPlanner_WhenActorTimedOut_Returns403AndPlannerStaysPublished() throws Exception {
        timeOut(moderator);

        mockMvc.perform(post("/api/moderation/planner/{id}/takedown", planner.id()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_TIMED_OUT"));

        assertThat(reloaded().takedown()).isEqualTo(new Takedown.Clear());
        assertThat(reloaded().publication().isPublished()).isTrue();
    }

    @Test
    void takedownPlanner_WhenAdminActorBanned_Returns403AndPlannerStaysPublished() throws Exception {
        ban(admin);

        mockMvc.perform(post("/api/moderation/planner/{id}/takedown", planner.id()).with(withAllowedOrigin())
                        .cookie(adminCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));

        assertThat(reloaded().takedown()).isEqualTo(new Takedown.Clear());
    }

    @Test
    void takedownPlanner_WhenActorUnrestricted_Returns200AndTakesDown() throws Exception {
        mockMvc.perform(post("/api/moderation/planner/{id}/takedown", planner.id()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isOk());

        assertThat(reloaded().takedown()).isInstanceOf(Takedown.TakenDown.class);
    }

    @Test
    void unpublishPlanner_WhenActorBanned_Returns403AndPlannerStaysPublished() throws Exception {
        ban(moderator);

        mockMvc.perform(put("/api/moderation/planner/{id}/unpublish", planner.id()).with(withAllowedOrigin())
                        .cookie(moderatorCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));

        assertThat(reloaded().publication().isPublished()).isTrue();
    }

    @Test
    void hideFromRecommended_WhenActorBanned_Returns403AndPlannerStaysListed() throws Exception {
        ban(moderator);

        mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", planner.id()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));

        assertThat(reloaded().listing()).isEqualTo(new Listing.Listed());
    }

    @Test
    void unhideFromRecommended_WhenActorBanned_Returns403AndPlannerStaysHidden() throws Exception {
        plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                admin.getId(), "Hidden before the ban", planner.id().toString());
        ban(moderator);

        mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", planner.id()).with(withAllowedOrigin())
                        .cookie(moderatorCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));

        assertThat(reloaded().listing()).isInstanceOf(Listing.Hidden.class);
    }

    @Test
    void deleteComment_WhenActorBanned_Returns403AndCommentSurvives() throws Exception {
        PlannerComment comment = StoredComments.save(transactionManager, plannerCommentRepository, new JdbcTemplate(dataSource), new PlannerComment(
                planner.id(), owner.getId(), null, 0), "A comment to be moderated");
        ban(moderator);

        mockMvc.perform(post("/api/moderation/comments/{publicId}/delete", comment.getPublicId()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));

        assertThat(plannerCommentRepository.findRowById(comment.getId()).orElseThrow().isDeleted()).isFalse();
    }

    @Test
    void timeoutUser_WhenActorBanned_Returns403AndTargetStaysActive() throws Exception {
        ban(moderator);

        mockMvc.perform(post("/api/moderation/user/{suffix}/timeout", owner.getUsernameSuffix()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content("{\"durationMinutes\":60,\"reason\":\"Repeated harassment reports\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));

        assertThat(userRepository.findById(owner.getId()).orElseThrow().getTimeoutUntil()).isNull();
    }

    @Test
    void banUser_WhenAdminActorTimedOut_Returns403AndTargetStaysUnbanned() throws Exception {
        timeOut(admin);

        mockMvc.perform(post("/api/moderation/user/{suffix}/ban", owner.getUsernameSuffix()).with(withAllowedOrigin())
                        .cookie(adminCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_TIMED_OUT"));

        assertThat(userRepository.findById(owner.getId()).orElseThrow().getBannedAt()).isNull();
    }

    @Test
    void takedownPlanner_WhenActorDemoted_Returns403ForbiddenAndPlannerStaysPublished() throws Exception {
        AccountRows.changeRole(transactionTemplate, userRepository, moderator.getId(), UserRole.NORMAL, Instant.now());

        mockMvc.perform(post("/api/moderation/planner/{id}/takedown", planner.id()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(reloaded().takedown()).isEqualTo(new Takedown.Clear());
        assertThat(reloaded().publication().isPublished()).isTrue();
    }

    @Test
    void listUsers_WhenActorBanned_Returns403() throws Exception {
        ban(moderator);

        mockMvc.perform(get("/api/moderation/users").cookie(moderatorCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));
    }

    @Test
    void changeRole_WhenAdminActorDemotedToModerator_Returns403ForbiddenAndRoleStays() throws Exception {
        AccountRows.changeRole(transactionTemplate, userRepository, admin.getId(), UserRole.MODERATOR, Instant.now());

        mockMvc.perform(put("/api/admin/user/{id}/role", owner.getId()).with(withAllowedOrigin())
                        .cookie(adminCookie)
                        .contentType(APPLICATION_JSON)
                        .content("{\"role\":\"MODERATOR\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(userRepository.findById(owner.getId()).orElseThrow().getRole()).isEqualTo(UserRole.NORMAL);
    }

    @Test
    void timeoutUser_WhenActorBannedAndBodyInvalid_Returns403NotValidationError() throws Exception {
        ban(moderator);

        mockMvc.perform(post("/api/moderation/user/{suffix}/timeout", owner.getUsernameSuffix()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));
    }

    @Test
    void takedownPlanner_WhenActorAccountDeleted_Returns403Forbidden() throws Exception {
        AccountRows.softDelete(transactionTemplate, userRepository,
                moderator.getId(), Instant.now(), Instant.now().plus(30, ChronoUnit.DAYS));

        mockMvc.perform(post("/api/moderation/planner/{id}/takedown", planner.id()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(reloaded().takedown()).isEqualTo(new Takedown.Clear());
    }

    @Test
    void takedownPlanner_WhenTokenNamesNoUserRow_Returns403Forbidden() throws Exception {
        Cookie orphanCookie = AuthCookies.accessToken(
                jwtTokenService.generateAccessToken(Long.MAX_VALUE, UserRole.MODERATOR));

        mockMvc.perform(post("/api/moderation/planner/{id}/takedown", planner.id()).with(withAllowedOrigin())
                        .cookie(orphanCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(reloaded().takedown()).isEqualTo(new Takedown.Clear());
    }

    @Test
    void takedownPlanner_WhenActorBanned_RendersTheBanRefusalOfAnOrdinaryRoute() throws Exception {
        ban(moderator);

        JsonNode privileged = problemBody(post("/api/moderation/planner/{id}/takedown", planner.id())
                .with(withAllowedOrigin())
                .cookie(moderatorCookie)
                .contentType(APPLICATION_JSON)
                .content(REASON));
        JsonNode ordinary = problemBody(post("/api/planner/md/{id}/publish", UUID.randomUUID())
                .with(withAllowedOrigin())
                .cookie(moderatorCookie));

        assertThat(ordinary.path("code").asString()).isEqualTo("USER_BANNED");
        assertThat(fieldNames(privileged)).isEqualTo(fieldNames(ordinary));
        for (String field : List.of("type", "title", "status", "detail", "code", "message")) {
            assertThat(privileged.get(field)).as(field).isEqualTo(ordinary.get(field));
        }
    }

    @Test
    void removeTimeout_WhenActorBanned_Returns403AndTargetStaysTimedOut() throws Exception {
        timeOut(owner);
        ban(moderator);

        mockMvc.perform(post("/api/moderation/user/{suffix}/clear-timeout", owner.getUsernameSuffix()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));

        assertThat(userRepository.findById(owner.getId()).orElseThrow().getTimeoutUntil()).isAfter(Instant.now());
    }

    @Test
    void unbanUser_WhenActorBanned_Returns403AndTargetStaysBanned() throws Exception {
        ban(owner);
        ban(moderator);

        mockMvc.perform(post("/api/moderation/user/{suffix}/unban", owner.getUsernameSuffix()).with(withAllowedOrigin())
                        .cookie(moderatorCookie)
                        .contentType(APPLICATION_JSON)
                        .content(REASON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));

        assertThat(userRepository.findById(owner.getId()).orElseThrow().getBannedAt()).isNotNull();
    }

    @Test
    void takedownPlanner_WhenTheActorIsBannedAfterTheRouteCheck_RendersTheBanRefusalAndPlannerStaysPublished()
            throws Exception {
        CompletableFuture<MvcResult> takedown;
        try (Connection ban = dataSource.getConnection()) {
            ban.setAutoCommit(false);
            try (PreparedStatement update = ban.prepareStatement(BAN)) {
                update.setLong(1, admin.getId());
                update.setLong(2, moderator.getId());
                update.executeUpdate();
            }
            takedown = LockWaits.waiting(LockWaits.holding(ban), this::takedown,
                    "the takedown, past the route check, waiting on the actor's ban");
            ban.commit();
        }

        MvcResult refused = Hang.get(takedown, "the takedown after the ban commits");
        assertThat(refused.getResponse().getStatus()).isEqualTo(403);
        assertThat(objectMapper.readTree(refused.getResponse().getContentAsString()).path("code").asString())
                .isEqualTo("USER_BANNED");
        assertThat(reloaded().takedown()).isEqualTo(new Takedown.Clear());
        assertThat(reloaded().publication().isPublished()).isTrue();
    }

    @Test
    void takedownPlanner_WhenItHoldsTheActorBeforeABan_TakesDownAndTheBanWaitsForIt() throws Exception {
        CompletableFuture<MvcResult> takedown;
        CompletableFuture<Integer> ban;
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT planner_id FROM planner_content WHERE planner_id = UUID_TO_BIN(?) FOR UPDATE")) {
                lock.setString(1, planner.id().toString());
                lock.executeQuery().close();
            }
            takedown = LockWaits.waiting(LockWaits.holding(holder), this::takedown,
                    "the takedown holding its actor and waiting on the planner");
            ban = LockWaits.waiting(LockWaits.holding(holder), () -> new JdbcTemplate(dataSource)
                    .update(LockWaits.tagged(BAN), admin.getId(), moderator.getId()),
                    "the ban waiting on the takedown's hold of the actor");
            assertThat(ban).as("the ban waits for the takedown's shared lock on the actor").isNotDone();
            holder.commit();
        }

        assertThat(Hang.get(takedown, "the takedown after the planner is released").getResponse().getStatus())
                .isEqualTo(200);
        assertThat(Hang.get(ban, "the ban after the takedown commits")).isOne();
        assertThat(reloaded().takedown()).isInstanceOf(Takedown.TakenDown.class);
    }

    @Test
    void changeRole_WhenTheAdminIsBannedAfterTheRouteCheck_RefusesAsBannedAndKeepsTheRole() throws Exception {
        MvcResult refused = changeRoleAfterTheActorsRowChanges(owner, BAN, admin.getId(), admin.getId());

        assertRefusedWithTheRoleKept(refused, owner, "USER_BANNED");
    }

    @Test
    void changeRole_WhenTheAdminBelowTheTargetIsBannedAfterTheRouteCheck_RefusesAsBannedAndKeepsTheRole()
            throws Exception {
        User later = TestDataFactory.createTestUser(userRepository, "later@example.com");

        MvcResult refused = changeRoleAfterTheActorsRowChanges(later, BAN, admin.getId(), admin.getId());

        assertRefusedWithTheRoleKept(refused, later, "USER_BANNED");
    }

    @Test
    void changeRole_WhenTheAdminIsTimedOutAfterTheRouteCheck_RefusesAsTimedOutAndKeepsTheRole() throws Exception {
        MvcResult refused = changeRoleAfterTheActorsRowChanges(owner, TIME_OUT,
                Timestamp.from(Instant.now().plus(1, ChronoUnit.HOURS)), admin.getId());

        assertRefusedWithTheRoleKept(refused, owner, "USER_TIMED_OUT");
    }

    @Test
    void changeRole_WhenTheAdminIsDeactivatedAfterTheRouteCheck_RefusesAsForbiddenAndKeepsTheRole()
            throws Exception {
        MvcResult refused = changeRoleAfterTheActorsRowChanges(owner, DEACTIVATE,
                Timestamp.from(Instant.now().plus(30, ChronoUnit.DAYS)), admin.getId());

        assertRefusedWithTheRoleKept(refused, owner, "FORBIDDEN");
    }

    @Test
    void changeRole_WhenTheAdminIsDeactivatedAfterTheRouteCheckAndChangesTheirOwnRole_RefusesAsForbiddenAndKeepsTheRole()
            throws Exception {
        MvcResult refused = changeRoleAfterTheActorsRowChanges(admin, DEACTIVATE,
                Timestamp.from(Instant.now().plus(30, ChronoUnit.DAYS)), admin.getId());

        assertThat(refused.getResponse().getStatus()).isEqualTo(403);
        assertThat(objectMapper.readTree(refused.getResponse().getContentAsString()).path("code").asString())
                .isEqualTo("FORBIDDEN");
        assertThat(userRepository.findById(admin.getId()).orElseThrow().getRole()).isEqualTo(UserRole.ADMIN);
        assertThat(auditRowsOn(admin)).isZero();
    }

    @Test
    void changeRole_WhenItHoldsTheAdminBeforeABan_ChangesTheRoleAuditsOnceAndTheBanWaitsForIt() throws Exception {
        User later = TestDataFactory.createTestUser(userRepository, "later@example.com");
        CompletableFuture<MvcResult> change;
        CompletableFuture<Integer> ban;
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement("SELECT id FROM users WHERE id = ? FOR UPDATE")) {
                lock.setLong(1, later.getId());
                lock.executeQuery().close();
            }
            change = LockWaits.waiting(LockWaits.holding(holder), () -> changeRole(later),
                    "the role change holding its actor and waiting on the target");
            ban = LockWaits.waiting(LockWaits.holding(holder), () -> new JdbcTemplate(dataSource)
                    .update(LockWaits.tagged(BAN), admin.getId(), admin.getId()),
                    "the ban waiting on the role change's hold of the actor");
            assertThat(ban).as("the ban waits for the role change's shared lock on the actor").isNotDone();
            holder.commit();
        }

        assertThat(Hang.get(change, "the role change after the target is released").getResponse().getStatus())
                .isEqualTo(200);
        assertThat(Hang.get(ban, "the ban after the role change commits")).isOne();
        assertThat(userRepository.findById(later.getId()).orElseThrow().getRole()).isEqualTo(UserRole.MODERATOR);
        assertThat(auditRowsOn(later)).isOne();
    }

    private MvcResult changeRoleAfterTheActorsRowChanges(User target, String statement, Object... arguments)
            throws Exception {
        CompletableFuture<MvcResult> change;
        try (Connection writer = dataSource.getConnection()) {
            writer.setAutoCommit(false);
            try (PreparedStatement update = writer.prepareStatement(statement)) {
                for (int i = 0; i < arguments.length; i++) {
                    update.setObject(i + 1, arguments[i]);
                }
                update.executeUpdate();
            }
            change = LockWaits.waiting(LockWaits.holding(writer), () -> changeRole(target),
                    "the role change, past the route check, waiting on the change to its actor");
            writer.commit();
        }
        return Hang.get(change, "the role change after the actor's change commits");
    }

    private void assertRefusedWithTheRoleKept(MvcResult refused, User target, String code) throws Exception {
        assertThat(refused.getResponse().getStatus()).isEqualTo(403);
        assertThat(objectMapper.readTree(refused.getResponse().getContentAsString()).path("code").asString())
                .isEqualTo(code);
        assertThat(userRepository.findById(target.getId()).orElseThrow().getRole()).isEqualTo(UserRole.NORMAL);
        assertThat(auditRowsOn(target)).isZero();
    }

    private int auditRowsOn(User target) {
        return new JdbcTemplate(dataSource).queryForObject(
                "SELECT COUNT(*) FROM moderation_actions WHERE target_uuid = ?", Integer.class,
                target.getPublicId().toString());
    }

    private MvcResult changeRole(User target) {
        try {
            return mockMvc.perform(put("/api/admin/user/{id}/role", target.getId()).with(withAllowedOrigin())
                            .cookie(adminCookie)
                            .contentType(APPLICATION_JSON)
                            .content("{\"role\":\"MODERATOR\"}"))
                    .andReturn();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private MvcResult takedown() {
        try {
            return mockMvc.perform(post("/api/moderation/planner/{id}/takedown", planner.id()).with(withAllowedOrigin())
                            .cookie(moderatorCookie)
                            .contentType(APPLICATION_JSON)
                            .content(REASON))
                    .andReturn();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode problemBody(MockHttpServletRequestBuilder request) throws Exception {
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static Set<String> fieldNames(JsonNode body) {
        Set<String> names = new TreeSet<>();
        names.addAll(body.propertyNames());
        return names;
    }
}
