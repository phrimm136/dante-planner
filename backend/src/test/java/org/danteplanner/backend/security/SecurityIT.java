package org.danteplanner.backend.security;

import jakarta.servlet.http.Cookie;
import org.danteplanner.backend.integration.SharedMySqlContainerSupport;
import org.junit.jupiter.api.Tag;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.user.entity.User;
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

import static org.hamcrest.Matchers.containsString;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;

/**
 * Integration tests for security boundaries that controller tests cannot reach.
 *
 * <p>Tests CORS preflight handling, RBAC enforcement at HTTP layer, and rate limiting.
 * These tests verify the security infrastructure works correctly end-to-end.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class SecurityIT extends SharedMySqlContainerSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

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

    private Cookie regularUserCookie() {
        return AuthCookies.accessToken(regularUserToken);
    }

    private Cookie adminCookie() {
        return AuthCookies.accessToken(adminToken);
    }

    @Nested
    class CorsTests {

        @Test
        void preflight_WhenAllowedOrigin_Returns200() throws Exception {
            mockMvc.perform(options("/api/planner/md")
                            .header("Origin", "http://localhost:5173")
                            .header("Access-Control-Request-Method", "GET"))
                    .andExpect(status().isOk());
        }

        @Test
        void preflight_WhenAllowedOrigin_ReturnsAllowOriginHeader() throws Exception {
            mockMvc.perform(options("/api/planner/md")
                            .header("Origin", "http://localhost:5173")
                            .header("Access-Control-Request-Method", "GET"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        }

        @Test
        void preflight_WhenAllowedOrigin_ReturnsAllowMethodsHeader() throws Exception {
            mockMvc.perform(options("/api/planner/md")
                            .header("Origin", "http://localhost:5173")
                            .header("Access-Control-Request-Method", "GET"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Access-Control-Allow-Methods", containsString("GET")));
        }

        @Test
        void preflight_WhenAllowedOrigin_ReturnsAllowHeadersHeader() throws Exception {
            mockMvc.perform(options("/api/planner/md")
                            .header("Origin", "http://localhost:5173")
                            .header("Access-Control-Request-Method", "GET")
                            .header("Access-Control-Request-Headers", "Content-Type"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Access-Control-Allow-Headers", containsString("Content-Type")));
        }

        @Test
        void preflight_WhenItAsksForTheRetiredCsrfHeader_IsRefused() throws Exception {
            mockMvc.perform(options("/api/planner/md")
                            .header("Origin", "http://localhost:5173")
                            .header("Access-Control-Request-Method", "POST")
                            .header("Access-Control-Request-Headers", "X-CSRF-Token"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void preflight_WhenAllowedOrigin_ReturnsMaxAgeHeader() throws Exception {
            mockMvc.perform(options("/api/planner/md")
                            .header("Origin", "http://localhost:5173")
                            .header("Access-Control-Request-Method", "GET"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Access-Control-Max-Age", "3600"));
        }

        @Test
        void preflight_WhenDeniedOrigin_Returns403() throws Exception {
            mockMvc.perform(options("/api/planner/md")
                            .header("Origin", "http://evil.com")
                            .header("Access-Control-Request-Method", "GET"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void actualRequest_WhenPreflightSucceeded_Works() throws Exception {
            mockMvc.perform(options("/api/planner/md/recommended")
                            .header("Origin", "http://localhost:5173")
                            .header("Access-Control-Request-Method", "GET"))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/planner/md/recommended")
                            .header("Origin", "http://localhost:5173"))
                    .andExpect(status().isOk())
                    .andExpect(header().exists("Access-Control-Allow-Origin"));
        }
    }

    @Nested
    class RbacTests {

        @Test
        void adminEndpoint_WhenRegularUser_Returns403() throws Exception {
            StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, regularUser, true);

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", planner.id()).with(withAllowedOrigin())
                            .cookie(regularUserCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Test reason for hiding planner\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void adminEndpoint_WhenAdminUser_Returns200() throws Exception {
            StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, regularUser, true);

            mockMvc.perform(post("/api/moderation/planner/{id}/hide-from-recommended", planner.id()).with(withAllowedOrigin())
                            .cookie(adminCookie())
                            .contentType(APPLICATION_JSON)
                            .content("{\"reason\":\"Test reason for hiding planner\"}"))
                    .andExpect(status().isOk());
        }

        @Test
        void publicEndpoint_WhenNoAuth_Returns200() throws Exception {
            mockMvc.perform(get("/api/planner/md/recommended"))
                    .andExpect(status().isOk());
        }

        @Test
        void protectedEndpoint_WhenNoAuth_Returns401() throws Exception {
            mockMvc.perform(get("/api/planner/md"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void securityFilterChain_WhenAuthorizedUser_PrecedesControllerAnnotations() throws Exception {
            mockMvc.perform(get("/api/planner/md")
                            .cookie(regularUserCookie()))
                    .andExpect(status().isOk());
        }
    }

    @Nested
    class RateLimitTests {

        @Test
        void rateLimit_WhenPerUserIsolation_DifferentBuckets() throws Exception {
            for (int i = 0; i < 5; i++) {
                mockMvc.perform(get("/api/planner/md")
                                .cookie(regularUserCookie()))
                        .andExpect(status().isOk());
            }

            for (int i = 0; i < 5; i++) {
                mockMvc.perform(get("/api/planner/md")
                                .cookie(adminCookie()))
                        .andExpect(status().isOk());
            }

            mockMvc.perform(get("/api/planner/md")
                            .cookie(regularUserCookie()))
                    .andExpect(status().isOk());
        }

        @Test
        void rateLimit_WhenSeparateBucketsPerUser_NoInterference() throws Exception {
            for (int i = 0; i < 10; i++) {
                mockMvc.perform(get("/api/planner/md")
                                .cookie(regularUserCookie()))
                        .andExpect(status().isOk());
            }

            mockMvc.perform(get("/api/planner/md")
                            .cookie(adminCookie()))
                    .andExpect(status().isOk());
        }
    }
}
