package org.danteplanner.backend.integration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.exception.AccountDeletedException;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class AccountLocksIT extends SharedMySqlContainerSupport {

    private static final String TRANSACTION_STATE =
            "SELECT trx_state FROM information_schema.innodb_trx WHERE trx_mysql_thread_id = ?";

    @Autowired
    private AccountLocks accountLocks;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    private TransactionTemplate transaction;

    private User user;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        user = TestDataFactory.createTestUser(userRepository, "account-locks@example.com");
    }

    @Test
    void hold_WhenTheAccountIsActive_ReturnsItsFacts() {
        HeldAccount held = transaction.execute(status -> accountLocks.hold(user.getId()));

        assertThat(held.userId()).isEqualTo(user.getId());
        assertThat(held.role()).isEqualTo(user.getRole());
        assertThat(held.bannedAt()).isInstanceOf(Option.None.class);
    }

    @Test
    void hold_WhenTheAccountIsDeactivated_ThrowsAccountDeleted() {
        jdbc.update("UPDATE users SET deleted_at = NOW(6) WHERE id = ?", user.getId());

        assertThatThrownBy(() -> transaction.execute(status -> accountLocks.hold(user.getId())))
                .isInstanceOf(AccountDeletedException.class)
                .hasMessage("Account with ID " + user.getId() + " has been deleted");
    }

    @Test
    void hold_WhenAnotherTransactionHoldsTheAccount_ProceedsAtOnce() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> first = holdUntil(release);
        try {
            CompletableFuture<HeldAccount> second = CompletableFuture.supplyAsync(
                    () -> transaction.execute(status -> accountLocks.hold(user.getId())));

            assertThat(Hang.get(second, "the second hold beside the first").userId()).isEqualTo(user.getId());
        } finally {
            release.countDown();
            Hang.get(first, "the first hold after its release");
        }
    }

    @Test
    void own_WhenAnotherTransactionHoldsTheAccount_WaitsUntilItCommits() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> first = holdUntil(release);
        AtomicLong ownerConnection = new AtomicLong();
        CompletableFuture<OwnedAccount> second;
        try {
            second = CompletableFuture.supplyAsync(() -> transaction.execute(status -> {
                ownerConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                return accountLocks.own(user.getId());
            }));

            Hang.until(() -> second.isDone() || ownerConnection.get() != 0
                    && List.of("LOCK WAIT").equals(jdbc.queryForList(TRANSACTION_STATE, String.class,
                            ownerConnection.get())), "the exclusive lock queueing behind the shared one");
            assertThat(second).as("the exclusive lock waits while the shared one is held").isNotDone();
        } finally {
            release.countDown();
            Hang.get(first, "the first hold after its release");
        }

        assertThat(Hang.get(second, "the exclusive lock after the hold commits").userId()).isEqualTo(user.getId());
    }

    @Test
    void hold_WhenABanCommitsAfterTheEntityWasLoaded_ReadsTheBanUnderTheLock() {
        Instant bannedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        List<Option<Instant>> seen = transaction.execute(status -> {
            User loaded = userRepository.findById(user.getId()).orElseThrow();
            commitBan(bannedAt);
            return List.of(Option.fromNullable(loaded.getBannedAt()), accountLocks.hold(user.getId()).bannedAt());
        });
        Instant committed = transaction.execute(
                status -> userRepository.findById(user.getId()).orElseThrow().getBannedAt());

        assertThat(committed).isNotNull();
        assertThat(seen).containsExactly(new Option.None<>(), new Option.Some<>(committed));
    }

    private CompletableFuture<Void> holdUntil(CountDownLatch release) {
        CountDownLatch held = new CountDownLatch(1);
        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> transaction.executeWithoutResult(status -> {
            accountLocks.hold(user.getId());
            held.countDown();
            Hang.await(release, "the test releasing the first hold");
        }));
        Hang.await(held, "the first hold taking its lock");
        return first;
    }

    private void commitBan(Instant bannedAt) {
        try (Connection other = dataSource.getConnection();
                PreparedStatement ban = other.prepareStatement("UPDATE users SET banned_at = ? WHERE id = ?")) {
            other.setAutoCommit(true);
            ban.setTimestamp(1, Timestamp.from(bannedAt));
            ban.setLong(2, user.getId());
            ban.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
