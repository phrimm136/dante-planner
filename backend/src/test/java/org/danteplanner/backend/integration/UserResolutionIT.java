package org.danteplanner.backend.integration;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.repository.UserSettingsRepository;
import org.danteplanner.backend.user.service.UserService;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import org.danteplanner.backend.user.api.AuthProviderType;

/**
 * User resolution seam: resolving a brand-new provider identity creates the user and its
 * settings row together, two concurrent first-logins for the same identity converge on a
 * single user with both callers succeeding, and resolving a returning user writes nothing.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class UserResolutionIT extends SharedMySqlContainerSupport {


    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserSettingsRepository userSettingsRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Map<String, String> identity(String providerId) {
        return Map.of("id", providerId, "email", providerId + "@example.com");
    }

    @Test
    void userResolve_WhenNewUser_CreatesSettingsRowAtomically() {
        Map<String, String> identity = identity("resolve-new-001");
        User created = userService.findOrCreateUser("google", identity.get("id"), identity.get("email"));

        assertThat(created.getId()).isNotNull();
        assertThat(userSettingsRepository.findByUserId(created.getId()))
                .as("a newly resolved user must get its settings row in the same resolution")
                .isPresent();
    }

    @Test
    void oauthRace_WhenDuplicateKeyLoser_RetriesAndFinds() throws Exception {
        Map<String, String> identity = identity("resolve-race-001");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier barrier = new CyclicBarrier(2);
            Future<User> a = pool.submit(() -> raced(barrier, identity));
            Future<User> b = pool.submit(() -> raced(barrier, identity));

            User ra = Hang.get(a, "the first racing resolve");
            User rb = Hang.get(b, "the second racing resolve");

            assertThat(ra).as("first caller resolves a user").isNotNull();
            assertThat(rb).as("second caller resolves a user").isNotNull();
            assertThat(ra.getId()).isEqualTo(rb.getId());
            assertThat(userRepository.findByProviderAndProviderId(
                    AuthProviderType.GOOGLE, "resolve-race-001"))
                    .isPresent();
            assertThat(usersWithProviderId("resolve-race-001"))
                    .as("the race must converge on exactly one user")
                    .isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    private User raced(CyclicBarrier barrier, Map<String, String> identity) throws Exception {
        Hang.await(barrier, "both resolves reaching the barrier");
        return userService.findOrCreateUser("google", identity.get("id"), identity.get("email"));
    }

    @Test
    void userResolve_WhenReturningUser_NoWrites() {
        User existing = TestDataFactory.createTestUser(userRepository, "returning@example.com");

        User resolved = userService.findOrCreateUser("google", existing.getProviderId(), existing.getEmail());

        assertThat(resolved.getId()).isEqualTo(existing.getId());
        // Counting rows for this provider id rather than the table: a bare count() would also
        // move when a concurrent class inserts, and a before/after delta races the same way.
        assertThat(usersWithProviderId(existing.getProviderId()))
                .as("resolving a returning user inserts nothing")
                .isEqualTo(1L);
    }

    private long usersWithProviderId(String providerId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users WHERE provider_id = ?", Long.class,
                providerId);
    }
}
