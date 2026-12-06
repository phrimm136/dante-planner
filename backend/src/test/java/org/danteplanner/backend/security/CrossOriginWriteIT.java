package org.danteplanner.backend.security;

import java.util.UUID;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.integration.SharedMySqlContainerSupport;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.OriginMockMvcSupport;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class CrossOriginWriteIT extends SharedMySqlContainerSupport {

    private static final String SIBLING_SUBDOMAIN = "https://evil.dante-planner.com";
    private static final String API_HOST = "http://localhost";
    private static final String REFUSED_CODE = "CROSS_ORIGIN_WRITE_REFUSED";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private PlannerCommentRepository commentRepository;

    private UUID plannerId;
    private Cookie auth;

    @BeforeEach
    void setUp() {
        User owner = TestDataFactory.createTestUser(userRepository, "cross-origin-write@example.com");
        plannerId = TestDataFactory.createTestPlanner(plannerSeeds, owner, true).id();
        auth = AuthCookies.accessToken(TestDataFactory.generateAccessToken(jwtTokenService, owner));
    }

    private MockHttpServletRequestBuilder comment() {
        return post("/api/planner/{id}/comments", plannerId)
                .cookie(auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"cross-origin probe\"}");
    }

    private ResultActions commentFrom(String origin) throws Exception {
        return mockMvc.perform(comment().header(HttpHeaders.ORIGIN, origin));
    }

    private int commentsOnThePlanner() {
        return commentRepository.findByPlannerId(plannerId).size();
    }

    @Test
    void comment_WhenSentFromASiblingSubdomain_IsRefusedByCorsAndWritesNoRow() throws Exception {
        commentFrom(SIBLING_SUBDOMAIN)
                .andExpect(status().isForbidden())
                .andExpect(content().string("Invalid CORS request"));

        assertThat(commentsOnThePlanner()).isZero();
    }

    @Test
    void comment_WhenTheOriginIsTheApiHostItself_IsRefusedWithTheCodeAndWritesNoRow() throws Exception {
        commentFrom(API_HOST)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(REFUSED_CODE));

        assertThat(commentsOnThePlanner()).isZero();
    }

    @Test
    void comment_WhenNoOriginIsSent_IsRefusedWithTheCodeAndWritesNoRow() throws Exception {
        mockMvc.perform(comment())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(REFUSED_CODE));

        assertThat(commentsOnThePlanner()).isZero();
    }

    @Test
    void comment_WhenSentFromTheAllowedOrigin_IsWritten() throws Exception {
        commentFrom(OriginMockMvcSupport.ALLOWED_ORIGIN)
                .andExpect(status().isCreated());

        assertThat(commentsOnThePlanner()).isOne();
    }
}
