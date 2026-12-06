package org.danteplanner.backend.controller;

import jakarta.servlet.http.Cookie;
import org.danteplanner.backend.integration.SharedMySqlContainerSupport;
import org.junit.jupiter.api.Tag;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;

/**
 * Tier-2 wire-contract tests for {@link AdminController}.
 *
 * <p>Covers the two role-management endpoints ({@code changeRole}, {@code getUserRole}) that
 * {@code AdminModerationControllerIT} does not exercise (that class targets the separate
 * {@code AdminModerationController} at {@code /api/moderation/planner}). Pins the
 * {@code UserRoleResponse} JSON shape plus the ADMIN authorization boundary
 * (non-admin NORMAL &rarr; 403, unauthenticated &rarr; 401).</p>
 *
 * <p>Unlike moderation responses, {@code UserRoleResponse} deliberately exposes {@code userId}
 * (admin-only role administration) — this test pins it as present.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class AdminControllerIT extends SharedMySqlContainerSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ModerationActionRepository moderationActionRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    private User regularUser;
    private User adminUser;
    private String regularUserToken;
    private String adminToken;

    @BeforeEach
    void setUp() {

        regularUser = TestDataFactory.createTestUser(userRepository, "user@example.com");
        adminUser = TestDataFactory.createAdmin(userRepository, "admin@example.com");

        regularUserToken = TestDataFactory.generateAccessToken(jwtTokenService, regularUser);
        adminToken = TestDataFactory.generateAccessToken(jwtTokenService, adminUser);
    }

    private Cookie adminCookie() {
        return AuthCookies.accessToken(adminToken);
    }

    private Cookie regularUserCookie() {
        return AuthCookies.accessToken(regularUserToken);
    }

    @Nested
    class ChangeRoleTests {

        @Test
        void changeRole_WhenAdmin_Returns200WithRoleShape() throws Exception {
            mockMvc.perform(put("/api/admin/user/{targetId}/role", regularUser.getId()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"role\":\"MODERATOR\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.userId").value(regularUser.getId()))
                    .andExpect(jsonPath("$.role").value("MODERATOR"))
                    .andExpect(jsonPath("$.email").value(regularUser.getEmail()));
        }

        @Test
        void changeRole_WhenTheRoleIsUnchanged_Returns409AndWritesNoAudit() throws Exception {
            mockMvc.perform(put("/api/admin/user/{targetId}/role", regularUser.getId()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"role\":\"NORMAL\"}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("ROLE_UNCHANGED"));

            assertThat(userRepository.findById(regularUser.getId()).orElseThrow().getRole())
                    .isEqualTo(UserRole.NORMAL);
            assertThat(moderationActionRepository.findAll())
                    .extracting(ModerationAction::getTargetUuid)
                    .doesNotContain(regularUser.getPublicId().toString());
        }

        @Test
        void changeRole_WhenAnAdminKeepsTheirOwnRole_Returns409() throws Exception {
            mockMvc.perform(put("/api/admin/user/{targetId}/role", adminUser.getId()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"role\":\"ADMIN\"}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("ROLE_UNCHANGED"));
        }

        @Test
        void changeRole_WhenAnotherAdminWouldKeepTheirRole_Returns403() throws Exception {
            User otherAdmin = TestDataFactory.createAdmin(userRepository, "other-admin@example.com");

            mockMvc.perform(put("/api/admin/user/{targetId}/role", otherAdmin.getId()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"role\":\"ADMIN\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }

        @Test
        void changeRole_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(put("/api/admin/user/{targetId}/role", regularUser.getId()).with(withAllowedOrigin())
                            .cookie(regularUserCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"role\":\"MODERATOR\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void changeRole_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(put("/api/admin/user/{targetId}/role", regularUser.getId()).with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content("{\"role\":\"MODERATOR\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class GetUserRoleTests {

        @Test
        void getUserRole_WhenAdmin_Returns200WithRoleShape() throws Exception {
            mockMvc.perform(get("/api/admin/user/{targetId}/role", regularUser.getId())
                            .cookie(adminCookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.userId").value(regularUser.getId()))
                    .andExpect(jsonPath("$.role").value(UserRole.NORMAL.name()));
        }

        @Test
        void getUserRole_WhenNormalUser_Returns403() throws Exception {
            mockMvc.perform(get("/api/admin/user/{targetId}/role", regularUser.getId())
                            .cookie(regularUserCookie()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void getUserRole_WhenUnauthenticated_Returns401() throws Exception {
            mockMvc.perform(get("/api/admin/user/{targetId}/role", regularUser.getId()))
                    .andExpect(status().isUnauthorized());
        }
    }
}
