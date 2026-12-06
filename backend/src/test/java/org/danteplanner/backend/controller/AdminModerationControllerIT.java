package org.danteplanner.backend.controller;

import org.danteplanner.backend.planner.repository.PlannerModerationRepository;
import org.danteplanner.backend.moderation.api.Listing;
import org.danteplanner.backend.planner.entity.PlannerModeration;
import jakarta.servlet.http.Cookie;
import org.danteplanner.backend.moderation.api.PlannerModerationTarget;
import org.danteplanner.backend.integration.SharedMySqlContainerSupport;
import org.junit.jupiter.api.Tag;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.entity.PlannerVote;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.planner.entity.VoteType;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.repository.PlannerVoteRepository;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class AdminModerationControllerIT extends SharedMySqlContainerSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;


    @Autowired

    private PlannerModerationRepository moderationRepository;

    @Autowired
    private PlannerVoteRepository voteRepository;

    @Autowired
    private PlannerStatsRepository statsRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private PlannerModerationTarget plannerTarget;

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

    @Nested
    class HideFromRecommendedTests {

        @Test
        void hideFromRecommended_WhenAdminRole_Returns200() throws Exception {
            String hideRequest = """
                {
                    "reason": "Inappropriate content violates community guidelines"
                }
                """;

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.isHiddenFromRecommended()).isTrue();
        }

        @Test
        void hideFromRecommended_WhenModeratorRole_Returns200() throws Exception {
            String hideRequest = """
                {
                    "reason": "Contains misleading information that could harm users"
                }
                """;

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(moderatorCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isOk());
        }

        @Test
        void hideFromRecommended_WhenRegularUser_Returns403() throws Exception {
            String hideRequest = """
                {
                    "reason": "Test reason that should not work"
                }
                """;

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(regularUserCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isForbidden());
        }

        @Test
        void hideFromRecommended_WhenUnauthenticated_Returns401() throws Exception {
            String hideRequest = """
                {
                    "reason": "Test reason without authentication"
                }
                """;

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void hideFromRecommended_WhenShortReason_Returns200() throws Exception {
            String hideRequest = """
                {
                    "reason": "Too short"
                }
                """;

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isOk());
        }

        @Test
        void hideFromRecommended_WhenLongReason_Returns400() throws Exception {
            String longReason = "x".repeat(501);
            String hideRequest = String.format("""
                {
                    "reason": "%s"
                }
                """, longReason);

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value(containsString("Reason must be at most 500 characters")));
        }

        @Test
        void hideFromRecommended_WhenNullReason_Returns400() throws Exception {
            String hideRequest = """
                {
                    "reason": null
                }
                """;

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void hideFromRecommended_WhenValidReason_SetsHiddenFlag() throws Exception {
            String hideRequest = """
                {
                    "reason": "This planner contains inappropriate content that violates community guidelines"
                }
                """;

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.isHiddenFromRecommended()).isTrue();
        }

        @Test
        void hideFromRecommended_WhenValidReason_SetsHiddenAt() throws Exception {
            String hideRequest = """
                {
                    "reason": "This planner violates community standards and must be hidden"
                }
                """;

            Instant beforeHide = Instant.now();

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.getHiddenAt()).isNotNull();
            assertThat(updated.getHiddenAt()).isAfterOrEqualTo(beforeHide);
        }

        @Test
        void hideFromRecommended_WhenValidReason_SetsModeratorId() throws Exception {
            String hideRequest = """
                {
                    "reason": "Content violates guidelines and requires moderation action"
                }
                """;

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.getHiddenByModeratorId()).isEqualTo(adminUser.getId());
        }

        @Test
        void hideFromRecommended_WhenValidReason_SetsHideReason() throws Exception {
            String reason = "This planner contains inappropriate content that violates community guidelines";
            String hideRequest = String.format("""
                {
                    "reason": "%s"
                }
                """, reason);

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.getHiddenReason()).isEqualTo(reason);
        }

        @Test
        void hideFromRecommended_WhenValidReason_SetsAllMetadata() throws Exception {
            String reason = "Comprehensive metadata test - violations of community standards detected";
            String hideRequest = String.format("""
                {
                    "reason": "%s"
                }
                """, reason);

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.isHiddenFromRecommended()).isTrue();
            assertThat(updated.getHiddenAt()).isNotNull();
            assertThat(updated.getHiddenByModeratorId()).isEqualTo(adminUser.getId());
            assertThat(updated.getHiddenReason()).isEqualTo(reason);
        }

        @Test
        void hideFromRecommended_WhenVotes_PreservesVotes() throws Exception {
            PlannerVote vote1 = new PlannerVote(regularUser.getId(), testPlanner.id(), VoteType.UP);
            plannerSeeds.persist(vote1);

            PlannerVote vote2 = new PlannerVote(adminUser.getId(), testPlanner.id(), VoteType.UP);
            plannerSeeds.persist(vote2);

            plannerSeeds.persist(PlannerStats.builder()
                    .plannerId(testPlanner.id())
                    .upvotes(2)
                    .build());

            String hideRequest = """
                {
                    "reason": "This planner violates community guidelines but votes must be preserved"
                }
                """;

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content(hideRequest))
                    .andExpect(status().isOk());

            assertThat(voteRepository.findByUserIdAndPlannerId(regularUser.getId(), testPlanner.id())).isPresent();
            assertThat(voteRepository.findByUserIdAndPlannerId(adminUser.getId(), testPlanner.id())).isPresent();

            assertThat(statsRepository.findById(testPlanner.id()).orElseThrow().getUpvotes()).isEqualTo(2);
        }
    }

    @Nested
    class UnhideFromRecommendedTests {

        @Test
        void unhideFromRecommended_WhenAdminRole_Returns200() throws Exception {
            plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                    + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                    adminUser.getId(), "Test hide reason", testPlanner.id().toString());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie()))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.isHiddenFromRecommended()).isFalse();
        }

        @Test
        void unhideFromRecommended_WhenModeratorRole_Returns200() throws Exception {
            plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                    + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                    moderatorUser.getId(), "Test hide reason", testPlanner.id().toString());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(moderatorCookie()))
                    .andExpect(status().isOk());
        }

        @Test
        void unhideFromRecommended_WhenRegularUser_Returns403() throws Exception {
            plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                    + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                    adminUser.getId(), "Test hide reason", testPlanner.id().toString());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(regularUserCookie()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void unhideFromRecommended_WhenHiddenPlanner_ClearsHiddenFlag() throws Exception {
            plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                    + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                    adminUser.getId(), "Test hide reason", testPlanner.id().toString());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie()))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.isHiddenFromRecommended()).isFalse();
        }

        @Test
        void unhideFromRecommended_WhenHiddenPlanner_ClearsHiddenAt() throws Exception {
            plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                    + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                    adminUser.getId(), "Test hide reason", testPlanner.id().toString());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie()))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.getHiddenAt()).isNull();
        }

        @Test
        void unhideFromRecommended_WhenHiddenPlanner_ClearsModeratorId() throws Exception {
            plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                    + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                    adminUser.getId(), "Test hide reason", testPlanner.id().toString());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie()))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.getHiddenByModeratorId()).isNull();
        }

        @Test
        void unhideFromRecommended_WhenHiddenPlanner_ClearsHideReason() throws Exception {
            plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                    + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                    adminUser.getId(), "Test hide reason", testPlanner.id().toString());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie()))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.getHiddenReason()).isNull();
        }

        @Test
        void unhideFromRecommended_WhenHiddenPlanner_ClearsAllMetadata() throws Exception {
            plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                    + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                    adminUser.getId(), "Comprehensive metadata clearing test", testPlanner.id().toString());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie()))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.isHiddenFromRecommended()).isFalse();
            assertThat(updated.getHiddenAt()).isNull();
            assertThat(updated.getHiddenByModeratorId()).isNull();
            assertThat(updated.getHiddenReason()).isNull();
        }

        @Test
        void unhideFromRecommended_WhenAlreadyUnhidden_IsIdempotent() throws Exception {
            assertThat(testPlanner.listing()).isEqualTo(new Listing.Listed());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie()))
                    .andExpect(status().isOk());

            PlannerModeration updated = moderationRepository.findById(testPlanner.id()).orElseThrow();
            assertThat(updated.isHiddenFromRecommended()).isFalse();
        }

        @Test
        void unhideFromRecommended_WhenVotes_PreservesVotes() throws Exception {
            plannerSeeds.execute("UPDATE planner_moderation SET hidden_from_recommended = TRUE, hidden_by_moderator_id = ?1,"
                    + " hidden_reason = ?2, hidden_at = CURRENT_TIMESTAMP(6) WHERE planner_id = UUID_TO_BIN(?3)",
                    adminUser.getId(), "Test hide reason", testPlanner.id().toString());

            PlannerVote vote1 = new PlannerVote(regularUser.getId(), testPlanner.id(), VoteType.UP);
            plannerSeeds.persist(vote1);

            PlannerVote vote2 = new PlannerVote(moderatorUser.getId(), testPlanner.id(), VoteType.UP);
            plannerSeeds.persist(vote2);

            plannerSeeds.persist(PlannerStats.builder()
                    .plannerId(testPlanner.id())
                    .upvotes(2)
                    .build());

            mockMvc.perform(post("/api/moderation/planner/{id}/unhide-from-recommended", testPlanner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie()))
                    .andExpect(status().isOk());

            assertThat(voteRepository.findByUserIdAndPlannerId(regularUser.getId(), testPlanner.id())).isPresent();
            assertThat(voteRepository.findByUserIdAndPlannerId(moderatorUser.getId(), testPlanner.id())).isPresent();

            assertThat(statsRepository.findById(testPlanner.id()).orElseThrow().getUpvotes()).isEqualTo(2);
        }
    }
}
