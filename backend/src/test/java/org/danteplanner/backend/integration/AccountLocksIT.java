package org.danteplanner.backend.integration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalApplicationListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.OwnThread;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.AnyLifeOutcome;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnOutcome;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableOutcome;
import org.danteplanner.backend.user.api.UserNotFoundException;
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

    @Autowired
    private ConfigurableApplicationContext context;

    private TransactionTemplate transaction;

    private User user;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        user = TestDataFactory.createTestUser(userRepository, "account-locks@example.com");
    }

    @Test
    void hold_WhenTheAccountIsActive_ReturnsItsFacts() {
        List<Object> facts = transaction.execute(status -> {
            HeldAccount held = accountLocks.hold(user.getId());
            return List.of(held.userId(), held.role(), held.bannedAt());
        });

        assertThat(facts).containsExactly(user.getId(), user.getRole(), new Option.None<>());
    }

    @Test
    void hold_WhenTheTransactionRunsAtTheDefaultIsolation_IsRefusedWithoutALock() {
        TransactionTemplate defaultIsolation = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> defaultIsolation.execute(status -> accountLocks.hold(user.getId())))
                .hasMessageContaining("READ_COMMITTED or SERIALIZABLE");
    }

    @Test
    void hold_WhenTheTransactionIsSerializable_IsAdmitted() {
        TransactionTemplate serializable = new TransactionTemplate(transactionManager);
        serializable.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);

        Long held = serializable.execute(status -> accountLocks.hold(user.getId()).userId());

        assertThat(held).isEqualTo(user.getId());
    }

    @Test
    void userId_WhenAnAfterCommitListenerReadsTheProof_Throws() {
        List<Throwable> failures = new ArrayList<>();
        context.addApplicationListener(TransactionalApplicationListener.forPayload(TransactionPhase.AFTER_COMMIT,
                (ProofPublished published) -> {
                    try {
                        published.held().userId();
                    } catch (IllegalStateException dead) {
                        failures.add(dead);
                    }
                }));

        long readInside = transaction.execute(status -> {
            HeldAccount held = accountLocks.hold(user.getId());
            context.publishEvent(new ProofPublished(held));
            return held.userId();
        });

        assertThat(readInside).isEqualTo(user.getId());
        assertThat(failures).singleElement().extracting(Throwable::getMessage).asString()
                .contains("outside the transaction that took its lock");
    }

    @Test
    void ownAnyLife_WhenTheAccountIsLive_AnswersLiveWithItsFacts() {
        Object answer = transaction.execute(status -> switch (accountLocks.ownAnyLife(user.getId())) {
            case AnyLifeOutcome.Live(OwnedAccount owned) -> owned.userId();
            case AnyLifeOutcome.Deactivated deactivated -> deactivated;
        });

        assertThat(answer).isEqualTo(user.getId());
    }

    @Test
    void ownAnyLife_WhenTheAccountIsDeactivated_AnswersDeactivatedWithItsPurgeInstant() {
        jdbc.update("UPDATE users SET deleted_at = NOW(6), permanent_delete_scheduled_at = NOW(6) + INTERVAL 30 DAY"
                + " WHERE id = ?", user.getId());

        Object answer = transaction.execute(status -> switch (accountLocks.ownAnyLife(user.getId())) {
            case AnyLifeOutcome.Live live -> live;
            case AnyLifeOutcome.Deactivated(var deactivated) -> deactivated.purgeAt();
        });
        Instant committed = transaction.execute(
                status -> userRepository.findById(user.getId()).orElseThrow().getPermanentDeleteScheduledAt());

        assertThat(committed).isNotNull();
        assertThat(answer).isEqualTo(committed);
    }

    @Test
    void ownAnyLife_WhenTheRowIsMissing_ThrowsUserNotFound() {
        assertThatThrownBy(() -> transaction.execute(status -> accountLocks.ownAnyLife(Long.MAX_VALUE)))
                .isInstanceOf(UserNotFoundException.class)
                .hasMessage("User not found with id: " + Long.MAX_VALUE);
    }

    @Test
    void ownPurgeable_WhenThePurgeIsDue_AnswersPurgeable() {
        jdbc.update("UPDATE users SET deleted_at = ?, permanent_delete_scheduled_at = ? WHERE id = ?",
                Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")),
                Timestamp.from(Instant.parse("2026-02-01T00:00:00Z")), user.getId());

        Object answer = transaction.execute(status -> switch (
                accountLocks.ownPurgeable(user.getId(), Instant.parse("2026-03-01T00:00:00Z"))) {
            case PurgeableOutcome.Purgeable(var purgeable) -> purgeable.userId();
            case PurgeableOutcome.NotPurgeable none -> none;
        });

        assertThat(answer).isEqualTo(user.getId());
    }

    @Test
    void ownPurgeable_WhenThePurgeIsNotDueOrTheAccountIsLive_AnswersNotPurgeable() {
        User live = TestDataFactory.createTestUser(userRepository, "account-locks-live@example.com");
        jdbc.update("UPDATE users SET deleted_at = ?, permanent_delete_scheduled_at = ? WHERE id = ?",
                Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")),
                Timestamp.from(Instant.parse("2026-04-01T00:00:00Z")), user.getId());
        Instant cutoff = Instant.parse("2026-03-01T00:00:00Z");

        List<PurgeableOutcome> answers = transaction.execute(status -> List.of(
                accountLocks.ownPurgeable(user.getId(), cutoff), accountLocks.ownPurgeable(live.getId(), cutoff)));

        assertThat(answers).containsOnly(new PurgeableOutcome.NotPurgeable());
    }

    @Test
    void ownIfActive_WhenTheAccountIsActive_AnswersOwnedWithItsFacts() {
        Object answer = transaction.execute(status -> switch (accountLocks.ownIfActive(user.getId())) {
            case OwnOutcome.Owned(OwnedAccount owned) -> List.of(owned.userId(), owned.role());
            case OwnOutcome.Inactive inactive -> inactive;
        });

        assertThat(answer).isEqualTo(List.of(user.getId(), user.getRole()));
    }

    @Test
    void ownIfActive_WhenTheAccountIsDeactivatedOrMissing_AnswersInactive() {
        jdbc.update("UPDATE users SET deleted_at = NOW(6) WHERE id = ?", user.getId());

        List<OwnOutcome> answers = transaction.execute(status -> List.of(
                accountLocks.ownIfActive(user.getId()), accountLocks.ownIfActive(Long.MAX_VALUE)));

        assertThat(answers).containsOnly(new OwnOutcome.Inactive());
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
            CompletableFuture<Long> second = OwnThread.supply(
                    () -> transaction.execute(status -> accountLocks.hold(user.getId()).userId()));

            assertThat(Hang.get(second, "the second hold beside the first")).isEqualTo(user.getId());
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
        CompletableFuture<Long> second;
        try {
            second = OwnThread.supply(() -> transaction.execute(status -> {
                ownerConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                return accountLocks.own(user.getId()).userId();
            }));

            Hang.until(() -> second.isDone() || ownerConnection.get() != 0
                    && List.of("LOCK WAIT").equals(jdbc.queryForList(TRANSACTION_STATE, String.class,
                            ownerConnection.get())), "the exclusive lock queueing behind the shared one");
            assertThat(second).as("the exclusive lock waits while the shared one is held").isNotDone();
        } finally {
            release.countDown();
            Hang.get(first, "the first hold after its release");
        }

        assertThat(Hang.get(second, "the exclusive lock after the hold commits")).isEqualTo(user.getId());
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

    private record ProofPublished(HeldAccount held) {
    }

    private CompletableFuture<Void> holdUntil(CountDownLatch release) {
        CountDownLatch held = new CountDownLatch(1);
        CompletableFuture<Void> first = OwnThread.run(() -> transaction.executeWithoutResult(status -> {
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
