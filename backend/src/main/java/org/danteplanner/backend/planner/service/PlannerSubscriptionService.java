package org.danteplanner.backend.planner.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.planner.dto.Subscription;
import org.danteplanner.backend.planner.repository.PlannerSubscriptionRepository;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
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
    private final Clock clock;

    @Transactional
    public void subscribe(Long userId, UUID plannerId) {
        accessGuard.checkPublished(plannerId);

        subscriptionRepository.subscribe(userId, plannerId, clock.instant());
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

    @Transactional
    public void createSubscription(Long userId, UUID plannerId) {
        switch (WriteOutcome.of(subscriptionRepository.insertIfAbsent(userId, plannerId, clock.instant()))) {
            case APPLIED -> log.debug("Auto-created subscription for user {} on planner {}", userId, plannerId);
            case NOTHING -> log.debug("Subscription already exists for user {} on planner {}", userId, plannerId);
        }
    }
}
