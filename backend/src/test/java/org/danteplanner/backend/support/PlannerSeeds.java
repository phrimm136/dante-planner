package org.danteplanner.backend.support;

import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import jakarta.persistence.EntityManager;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.PlannerLockOutcome;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.user.api.AccountLocks;

public record PlannerSeeds(EntityManager entityManager, PlannerRepository planners, AccountLocks accounts,
        RestrictionCheck restrictions, TransactionTemplate transactions) {

    public <T> T persist(T row) {
        transactions.executeWithoutResult(status -> entityManager.persist(row));
        return row;
    }

    public int execute(String sql, Object... parameters) {
        Integer rows = transactions.execute(status -> {
            jakarta.persistence.Query query = entityManager.createNativeQuery(sql);
            for (int index = 0; index < parameters.length; index++) {
                query.setParameter(index + 1, parameters[index]);
            }
            return query.executeUpdate();
        });
        return rows == null ? 0 : rows;
    }

    public void subscribe(long userId, UUID plannerId) {
        execute("INSERT IGNORE INTO planner_subscriptions (user_id, planner_id, enabled, created_at)"
                + " VALUES (?1, UUID_TO_BIN(?2), TRUE, CURRENT_TIMESTAMP(6))", userId, plannerId.toString());
    }

    public void asOwner(long userId, UUID plannerId, BiConsumer<UnrestrictedMember, LockedPlanner> write) {
        readCommitted().executeWithoutResult(status -> {
            UnrestrictedMember owner = restrictions.clear(accounts.hold(userId));
            write.accept(owner, locked(plannerId));
        });
    }

    public void underLock(UUID plannerId, Consumer<LockedPlanner> write) {
        readCommitted().executeWithoutResult(status -> write.accept(locked(plannerId)));
    }

    private TransactionTemplate readCommitted() {
        TransactionTemplate readCommitted = new TransactionTemplate(transactions.getTransactionManager());
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return readCommitted;
    }

    private LockedPlanner locked(UUID plannerId) {
        return switch (planners.lock(plannerId)) {
            case PlannerLockOutcome.Locked(LockedPlanner planner) -> planner;
            case PlannerLockOutcome.Absent absent ->
                    throw new IllegalStateException("no content row to lock for planner " + plannerId);
        };
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class Config {

        @Bean
        PlannerSeeds plannerSeeds(EntityManager entityManager, PlannerRepository planners, AccountLocks accounts,
                RestrictionCheck restrictions, TransactionTemplate transactions) {
            return new PlannerSeeds(entityManager, planners, accounts, restrictions, transactions);
        }
    }
}
