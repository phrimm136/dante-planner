package org.danteplanner.backend.integration;

import org.danteplanner.backend.moderation.api.ModerationActionType;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Tag;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.moderation.service.UserModerationService;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/**
 * Integration tests for ban enforcement across the full stack.
 * Tests end-to-end flow: ban user → attempt restricted action → verify 403.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class BanEnforcementIT extends SharedMySqlContainerSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerRepository plannerRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private ModerationActionRepository moderationActionRepository;

    @Autowired
    private UserModerationService userModerationService;

    @Autowired
    private JwtTokenService jwtTokenService;

    private User regularUser;
    private User adminUser;
    private String regularUserToken;

    @BeforeEach
    void setUp() {

        regularUser = TestDataFactory.createTestUser(userRepository, "user@example.com");
        adminUser = TestDataFactory.createAdmin(userRepository, "admin@example.com");

        regularUserToken = TestDataFactory.generateAccessToken(jwtTokenService, regularUser);
    }

    private Cookie userCookie() {
        return AuthCookies.accessToken(regularUserToken);
    }

    @Test
    void upsertPlanner_WhenOwnerBanned_KeepsPrivateWork() throws Exception {
        // Arrange - ban the user
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Test ban");

        UUID plannerId = UUID.randomUUID();

        String json = """
                {
                  "id": "%s",
                  "title": "Test Planner",
                  "plannerType": "MIRROR_DUNGEON",
                  "category": "5F",
                  "content": "{\\"selectedKeywords\\":[],\\"selectedBuffIds\\":[100],\\"selectedGiftKeyword\\":\\"Combustion\\",\\"selectedGiftIds\\":[\\"9001\\"],\\"equipment\\":{\\"01\\":{\\"identity\\":{\\"id\\":\\"10101\\",\\"uptie\\":4,\\"level\\":45},\\"egos\\":{\\"ZAYIN\\":{\\"id\\":\\"20101\\",\\"threadspin\\":4}}}},\\"deploymentOrder\\":[1],\\"skillEAState\\":{},\\"floorSelections\\":[],\\"observationGiftIds\\":[],\\"comprehensiveGiftIds\\":[],\\"sectionNotes\\":{}}",
                  "contentVersion": 6
                }
                """.formatted(plannerId);

        // Act & Assert
        mockMvc.perform(put("/api/planner/md/" + plannerId).with(withAllowedOrigin())
                        .cookie(userCookie())
                        .contentType(APPLICATION_JSON)
                        .content(json))
                .andExpect(r -> assertThat(r.getResponse().getStatus())
                        .as("a ban must not withdraw private planner work")
                        .isNotEqualTo(HttpStatus.FORBIDDEN.value()));
    }

    @Test
    void publish_WhenOwnerBanned_Returns403() throws Exception {
        // Arrange - create planner first (before ban)
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, regularUser, false);
        UUID plannerId = planner.id();

        // Ban the user
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Test ban");

        // Act & Assert
        mockMvc.perform(post("/api/planner/md/" + plannerId + "/publish").with(withAllowedOrigin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .cookie(userCookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code", is("USER_BANNED")));

        // Verify planner was not published
        StoredPlanner updated = plannerRepository.findAggregate(plannerId).orElseThrow();
        assertThat(updated.publication().isPublished()).isFalse();
    }

    @Test
    void createComment_WhenAuthorBanned_Returns403() throws Exception {
        // Arrange - create published planner
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, regularUser, true);

        // Ban the user
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Spam");

        String json = """
                {
                  "content": "Test comment"
                }
                """;

        // Act & Assert
        mockMvc.perform(post("/api/planner/" + planner.id() + "/comments").with(withAllowedOrigin())
                        .cookie(userCookie())
                        .contentType(APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code", is("USER_BANNED")));
    }

    @Test
    void unbanUser_WhenUnbanned_CanResumeOperations() {
        // Arrange - ban then unban
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Test ban");
        userModerationService.unbanUser(adminUser.getId(), regularUser.getId(), "Test unban");

        // Assert - user is no longer banned
        User refreshed = userRepository.findById(regularUser.getId()).orElseThrow();
        assertThat(refreshed.getBannedAt()).isNull();

        // Scoped to the user this test moderated: the table also holds every other test's actions.
        List<ModerationAction> actions = moderationActionRepository.findAll().stream()
                .filter(action -> regularUser.getPublicId().toString().equals(action.getTargetUuid()))
                .toList();
        assertThat(actions.size()).isEqualTo(2);
        assertThat(actions).extracting(ModerationAction::getActionType)
                .contains(ModerationActionType.BAN, ModerationActionType.UNBAN);
    }

    @Test
    void banUser_WhenBanned_LogsAuditAction() {
        // Arrange & Act
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Test reason");

        // Assert - verify audit log
        // Scoped to the user this test moderated: the table also holds every other test's actions.
        List<ModerationAction> actions = moderationActionRepository.findAll().stream()
                .filter(a -> regularUser.getPublicId().toString().equals(a.getTargetUuid()))
                .toList();
        assertThat(actions.size()).isEqualTo(1);

        ModerationAction action = actions.get(0);
        assertThat(action.getActionType()).isEqualTo(ModerationActionType.BAN);
        assertThat(action.getActorId()).isEqualTo(adminUser.getId());
        assertThat(action.getTargetUuid()).isEqualTo(regularUser.getPublicId().toString());
        assertThat(action.getReason()).isEqualTo("Test reason");
        assertThat(action.getCreatedAt()).isNotNull();
    }

    @Test
    void unbanUser_WhenUnbanned_LogsAuditAction() {
        // Arrange
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Test ban");

        // Act
        userModerationService.unbanUser(adminUser.getId(), regularUser.getId(), "Test unban");

        // Assert - verify both BAN and UNBAN logged
        // Scoped to the user this test moderated: the table also holds every other test's actions.
        List<ModerationAction> actions = moderationActionRepository.findAll().stream()
                .filter(action -> regularUser.getPublicId().toString().equals(action.getTargetUuid()))
                .toList();
        assertThat(actions.size()).isEqualTo(2);

        ModerationAction banAction = actions.stream()
                .filter(a -> a.getActionType() == ModerationActionType.BAN)
                .findFirst()
                .orElseThrow();
        assertThat(banAction.getReason()).isEqualTo("Test ban");

        ModerationAction unbanAction = actions.stream()
                .filter(a -> a.getActionType() == ModerationActionType.UNBAN)
                .findFirst()
                .orElseThrow();
        assertThat(unbanAction.getCreatedAt()).isNotNull();
    }

    @Test
    void concurrentRestrictions_WhenTimeoutAndBan_StillPermitPrivatePlannerWork() throws Exception {
        // Arrange - both timeout AND ban the user
        userModerationService.timeoutUser(adminUser.getId(), regularUser.getId(), 60, "Test timeout");
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Also banned");

        UUID plannerId = UUID.randomUUID();

        String json = """
                {
                  "id": "%s",
                  "title": "Test Planner",
                  "plannerType": "MIRROR_DUNGEON",
                  "category": "5F",
                  "content": "{\\"selectedKeywords\\":[],\\"selectedBuffIds\\":[100],\\"selectedGiftKeyword\\":\\"Combustion\\",\\"selectedGiftIds\\":[\\"9001\\"],\\"equipment\\":{\\"01\\":{\\"identity\\":{\\"id\\":\\"10101\\",\\"uptie\\":4,\\"level\\":45},\\"egos\\":{\\"ZAYIN\\":{\\"id\\":\\"20101\\",\\"threadspin\\":4}}}},\\"deploymentOrder\\":[1],\\"skillEAState\\":{},\\"floorSelections\\":[],\\"observationGiftIds\\":[],\\"comprehensiveGiftIds\\":[],\\"sectionNotes\\":{}}",
                  "contentVersion": 6
                }
                """.formatted(plannerId);

        // Act & Assert - neither restriction withdraws private planner work
        mockMvc.perform(put("/api/planner/md/" + plannerId).with(withAllowedOrigin())
                        .cookie(userCookie())
                        .contentType(APPLICATION_JSON)
                        .content(json))
                .andExpect(r -> assertThat(r.getResponse().getStatus())
                        .as("neither a timeout nor a ban withdraws private planner work")
                        .isNotEqualTo(HttpStatus.FORBIDDEN.value()));
    }

    @Test
    void getMe_WhenBannedUser_ReturnsBanStatus() throws Exception {
        // Arrange
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Test reason");

        // Act & Assert
        mockMvc.perform(get("/api/auth/me")
                        .cookie(userCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isBanned", is(true)))
                .andExpect(jsonPath("$.bannedAt").exists())
                .andExpect(jsonPath("$.banReason", is("Test reason")));
    }

    @Test
    void getMe_WhenTimedOutUser_ReturnsTimeoutStatus() throws Exception {
        // Arrange
        userModerationService.timeoutUser(adminUser.getId(), regularUser.getId(), 30, "Test timeout");

        // Act & Assert
        mockMvc.perform(get("/api/auth/me")
                        .cookie(userCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isTimedOut", is(true)))
                .andExpect(jsonPath("$.timeoutUntil").exists());
    }

    @Test
    void publish_WhenOwnerBannedAndTimedOut_IsRefusedByTheBanUntilItIsLifted() throws Exception {
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, regularUser, false);
        userModerationService.timeoutUser(adminUser.getId(), regularUser.getId(), 60, "Test timeout");
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Also banned");

        mockMvc.perform(post("/api/planner/md/" + planner.id() + "/publish").with(withAllowedOrigin()).cookie(userCookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code", is("USER_BANNED")));

        userModerationService.unbanUser(adminUser.getId(), regularUser.getId(), "Test unban");

        mockMvc.perform(post("/api/planner/md/" + planner.id() + "/publish").with(withAllowedOrigin()).cookie(userCookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code", is("USER_TIMED_OUT")));
    }

    @Test
    void getMe_WhenBannedAndTimedOut_ReturnsOnlyTheBanUntilItIsLifted() throws Exception {
        userModerationService.timeoutUser(adminUser.getId(), regularUser.getId(), 60, "Test timeout");
        userModerationService.banUser(adminUser.getId(), regularUser.getId(), "Also banned");

        mockMvc.perform(get("/api/auth/me").cookie(userCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isBanned", is(true)))
                .andExpect(jsonPath("$.bannedAt").exists())
                .andExpect(jsonPath("$.banReason", is("Also banned")))
                .andExpect(jsonPath("$.isTimedOut").doesNotExist())
                .andExpect(jsonPath("$.timeoutUntil").doesNotExist())
                .andExpect(jsonPath("$.timeoutReason").doesNotExist());

        userModerationService.unbanUser(adminUser.getId(), regularUser.getId(), "Test unban");

        mockMvc.perform(get("/api/auth/me").cookie(userCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isBanned").doesNotExist())
                .andExpect(jsonPath("$.isTimedOut", is(true)))
                .andExpect(jsonPath("$.timeoutUntil").exists())
                .andExpect(jsonPath("$.timeoutReason", is("Test timeout")));
    }
}
