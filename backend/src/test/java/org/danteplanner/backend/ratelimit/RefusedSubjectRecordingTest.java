package org.danteplanner.backend.ratelimit;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.lettuce.core.RedisConnectionException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.danteplanner.backend.auth.controller.AuthController;
import org.danteplanner.backend.shared.config.DeviceIdResolver;
import org.danteplanner.backend.shared.config.FrontendProperties;
import org.danteplanner.backend.shared.config.LoginRedirect;
import org.danteplanner.backend.shared.config.SecurityProperties;
import org.danteplanner.backend.shared.exception.ApiExceptionHandler;
import org.danteplanner.backend.shared.exception.ProblemWriter;
import org.danteplanner.backend.shared.ratelimit.RateLimitInterceptor;
import org.danteplanner.backend.shared.ratelimit.RateLimitPolicy;
import org.danteplanner.backend.shared.ratelimit.RateLimitProperties;
import org.danteplanner.backend.shared.ratelimit.RateLimitService;
import org.danteplanner.backend.shared.redis.RedisRoleHealth;
import org.danteplanner.backend.shared.util.CookieUtils;
import org.danteplanner.backend.support.InMemoryProxyManager;
import org.danteplanner.backend.support.RateLimitStores;
import org.danteplanner.backend.support.TestJsonMappers;
import org.danteplanner.fixture.ratelimit.DeclaredHandlerFixture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RefusedSubjectRecordingTest {

    private static final String REFUSED_SUBJECTS_GAUGE = "rate_limit.refused_subjects";
    private static final String FRONTEND_URL = "https://planner.example";

    private final InMemoryProxyManager rateLimitStore = new InMemoryProxyManager();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        CookieUtils cookieUtils = new CookieUtils(false, "", "Lax");
        FrontendProperties frontendProperties = new FrontendProperties(FRONTEND_URL);
        SecurityProperties securityProperties = new SecurityProperties();
        securityProperties.parseTrustedProxyIps();

        RateLimitInterceptor interceptor = new RateLimitInterceptor(
                new RateLimitService(rateLimitStore, buckets()),
                securityProperties,
                new DeviceIdResolver(cookieUtils),
                frontendProperties,
                new ProblemWriter(TestJsonMappers.springDefaults()),
                meterRegistry,
                new RedisRoleHealth());
        AuthController authController = new AuthController(
                null, null, null, cookieUtils, null, null, null, frontendProperties);

        mockMvc = MockMvcBuilders.standaloneSetup(authController, new DeclaredHandlerFixture())
                .addInterceptors(interceptor)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(7L, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void refusedSubjects_WhenARequestIsRefusedWithA429_CountsItsSubject() throws Exception {
        rateLimitStore.denyNext(TimeUnit.SECONDS.toNanos(1));

        mockMvc.perform(get("/api/fixture/inherited")).andExpect(status().isTooManyRequests());

        assertThat(refusedSubjects()).isEqualTo(1.0);
    }

    @Test
    void refusedSubjects_WhenARequestIsAdmitted_CountsNothing() throws Exception {
        mockMvc.perform(get("/api/fixture/inherited")).andExpect(status().isOk());

        assertThat(refusedSubjects()).isZero();
    }

    @Test
    void refusedSubjects_WhenAFailClosedRequestIsRefusedForAStoreOutage_CountsNothing() throws Exception {
        rateLimitStore.failNext(new RedisConnectionException("down"));

        mockMvc.perform(get("/api/fixture/fail-closed")).andExpect(status().isServiceUnavailable());

        assertThat(refusedSubjects()).isZero();
    }

    @Test
    void refusedSubjects_WhenABrowserNavigationIsRedirectedForTheRateLimit_CountsItsSubject() throws Exception {
        rateLimitStore.denyNext(TimeUnit.SECONDS.toNanos(1));

        mockMvc.perform(get("/api/auth/google/callback").param("code", "any").param("state", "any"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", FRONTEND_URL + LoginRedirect.RATE_LIMITED));

        assertThat(refusedSubjects()).isEqualTo(1.0);
    }

    private double refusedSubjects() {
        return meterRegistry.get(REFUSED_SUBJECTS_GAUGE).gauge().value();
    }

    private static RateLimitProperties buckets() {
        RateLimitProperties.BucketConfig bucket = new RateLimitProperties.BucketConfig(10, 10, 60);
        return RateLimitStores.limits(0, Map.of(RateLimitPolicy.CRUD, bucket, RateLimitPolicy.AUTH, bucket));
    }
}
