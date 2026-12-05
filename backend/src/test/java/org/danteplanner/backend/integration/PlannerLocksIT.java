package org.danteplanner.backend.integration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.PlannerLockOutcome;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.AnyLifeOutcome;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class PlannerLocksIT extends SharedMySqlContainerSupport {

    @Autowired
    private PlannerRepository plannerRepository;

    @Autowired
    private AccountLocks accountLocks;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    private TransactionTemplate transaction;

    private User owner;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        owner = TestDataFactory.createTestUser(userRepository, "planner-locks@example.com");
    }

    @Test
    void lock_WhenThePlannerHasNoContentRow_AnswersAbsent() {
        UUID missing = UUID.randomUUID();

        PlannerLockOutcome outcome = transaction.execute(status -> plannerRepository.lock(missing));

        assertThat(outcome).isEqualTo(new PlannerLockOutcome.Absent());
    }

    @Test
    void lock_WhenThePlannerExists_AnswersLockedForThatPlanner() {
        UUID id = TestDataFactory.planner(owner).published(false).save(plannerSeeds).id();

        UUID locked = transaction.execute(status -> switch (plannerRepository.lock(id)) {
            case PlannerLockOutcome.Locked(LockedPlanner planner) -> planner.id();
            case PlannerLockOutcome.Absent absent -> null;
        });

        assertThat(locked).isEqualTo(id);
    }

    @Test
    void lockAllOwnedBy_WhenTheOwnersPlannersLieOnBothSidesOfTheSignBit_LocksThemAscendingByTheStoredKey() {
        List<UUID> seeded = List.of(withHighBit(true), withHighBit(false), withHighBit(true), withHighBit(false));
        seeded.forEach(id -> TestDataFactory.planner(owner).id(id).published(false).save(plannerSeeds));

        List<UUID> locked = transaction.execute(status -> plannerRepository
                .lockAllOwnedBy(accountLocks.own(owner.getId())).planners().stream().map(LockedPlanner::id).toList());

        List<UUID> expected = new ArrayList<>(seeded);
        expected.sort(LockOrder::compareStoredKeys);
        assertThat(locked).containsExactlyElementsOf(expected);
    }

    @Test
    void lockAllOwnedBy_WhenTheOwnerIsDeactivated_LocksTheOwnersPlannersUnderTheDeactivatedProof() {
        UUID id = TestDataFactory.planner(owner).published(false).save(plannerSeeds).id();
        jdbc.update("UPDATE users SET deleted_at = NOW(6), permanent_delete_scheduled_at = NOW(6) + INTERVAL 30 DAY"
                + " WHERE id = ?", owner.getId());

        List<UUID> locked = transaction.execute(status -> switch (accountLocks.ownAnyLife(owner.getId())) {
            case AnyLifeOutcome.Deactivated(var deactivated) ->
                    plannerRepository.lockAllOwnedBy(deactivated).planners().stream().map(LockedPlanner::id).toList();
            case AnyLifeOutcome.Live live -> List.of();
        });

        assertThat(locked).containsExactly(id);
    }

    private static UUID withHighBit(boolean set) {
        long high = (ThreadLocalRandom.current().nextLong() & 0x7fff_ffff_ffff_0fffL) | 0x4000L;
        long low = (ThreadLocalRandom.current().nextLong() & 0x3fff_ffff_ffff_ffffL) | 0x8000_0000_0000_0000L;
        return new UUID(set ? high | Long.MIN_VALUE : high, low);
    }
}
