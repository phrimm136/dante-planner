package org.danteplanner.backend.planner.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.planner.dto.Subscription;
import org.danteplanner.backend.planner.repository.PlannerSubscriptionRepository;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.user.api.AccountLocks;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

/**
 * Service for managing planner subscriptions.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlannerSubscriptionService {

    private final PlannerSubscriptionRepository subscriptionRepository;
    private final PlannerAccessGuard accessGuard;
    private final AccountLocks accountLocks;
    private final RestrictionCheck restrictionCheck;
    private final Clock clock;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void subscribe(Long userId, UUID plannerId) {
        UnrestrictedMember member = restrictionCheck.clear(accountLocks.hold(userId));
        accessGuard.checkPublished(plannerId);

        subscriptionRepository.subscribe(member, plannerId, clock.instant());
        FreshnessDeclarations.declare(new FreshnessScope.Planner(plannerId));
        log.debug("User {} subscribed to planner {}", userId, plannerId);
    }

    @Transactional
    public void unsubscribe(Long userId, UUID plannerId) {
        subscriptionRepository.unsubscribe(userId, plannerId);
        FreshnessDeclarations.declare(new FreshnessScope.Planner(plannerId));
        log.debug("User {} unsubscribed from planner {}", userId, plannerId);
    }

    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Subscription subscriptionOf(Long userId, UUID plannerId) {
        return subscriptionRepository.existsByUserIdAndPlannerIdAndEnabledTrue(userId, plannerId)
                ? Subscription.SUBSCRIBED
                : Subscription.NOT_SUBSCRIBED;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void createSubscription(LockedPlanner planner, UnrestrictedMember owner) {
        switch (WriteOutcome.of(subscriptionRepository.insertIfAbsent(planner, owner, clock.instant()))) {
            case APPLIED -> log.debug("Auto-created subscription for user {} on planner {}", owner.userId(),
                    planner.id());
            case NOTHING -> log.debug("Subscription already exists for user {} on planner {}", owner.userId(),
                    planner.id());
        }
    }
}
