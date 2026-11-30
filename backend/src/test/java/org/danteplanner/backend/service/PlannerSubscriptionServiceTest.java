package org.danteplanner.backend.service;
import org.danteplanner.backend.planner.dto.Subscription;
import org.danteplanner.backend.planner.api.Visibility;
import org.danteplanner.backend.planner.api.PlannerThread;
import org.danteplanner.backend.planner.service.PlannerSubscriptionService;

import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerSubscriptionRepository;
import org.danteplanner.backend.planner.service.PlannerAccessGuard;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.danteplanner.backend.support.Rejections.assertRejected;

/**
 * Unit tests for PlannerSubscriptionService.
 *
 * <p>Tests subscription business logic in isolation using Mockito mocks.</p>
 */
@ExtendWith(MockitoExtension.class)
class PlannerSubscriptionServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-23T00:00:00Z");

    private static final long PLANNER_OWNER_ID = 41L;

    @Mock
    private PlannerSubscriptionRepository subscriptionRepository;

    @Mock
    private PlannerRepository plannerRepository;

    private PlannerSubscriptionService subscriptionService;

    private User testUser;
    private UUID plannerId;

    @BeforeEach
    void setUp() {
        subscriptionService = new PlannerSubscriptionService(
                subscriptionRepository, new PlannerAccessGuard(null, plannerRepository),
                Clock.fixed(NOW, ZoneOffset.UTC));

        testUser = TestDataFactory.unsavedUser(1L);

        plannerId = UUID.randomUUID();
    }

    private void published() {
        when(plannerRepository.findThread(plannerId))
                .thenReturn(Optional.of(new PlannerThread(plannerId, PLANNER_OWNER_ID, Visibility.SHOWN)));
    }

    @Test
    void subscribe_WhenPublished_WritesTheSubscribedState() {
        published();

        subscriptionService.subscribe(testUser.getId(), plannerId);

        verify(subscriptionRepository).subscribe(testUser.getId(), plannerId, NOW);
        verifyNoMoreInteractions(subscriptionRepository);
    }

    @Test
    void unsubscribe_WhenThePlannerIsNotReadable_WritesTheUnsubscribedStateWithoutAskingForIt() {
        subscriptionService.unsubscribe(testUser.getId(), plannerId);

        verify(subscriptionRepository).unsubscribe(testUser.getId(), plannerId);
        verifyNoMoreInteractions(subscriptionRepository);
        verifyNoInteractions(plannerRepository);
    }

    @Test
    void subscribe_WhenPlannerMissing_WritesNothing() {
        when(plannerRepository.findThread(plannerId)).thenReturn(Optional.empty());

        assertRejected(() -> subscriptionService.subscribe(testUser.getId(), plannerId)).withCode("PLANNER_NOT_FOUND");

        verifyNoInteractions(subscriptionRepository);
    }

    @Nested
    class SubscriptionOfTests {

        @Test
        void subscriptionOf_WhenSubscribedAndEnabled_ReturnsSubscribed() {
            when(subscriptionRepository.existsByUserIdAndPlannerIdAndEnabledTrue(testUser.getId(), plannerId)).thenReturn(true);

            assertThat(subscriptionService.subscriptionOf(testUser.getId(), plannerId)).isEqualTo(Subscription.SUBSCRIBED);
        }

        @Test
        void subscriptionOf_WhenSubscribedButDisabled_ReturnsNotSubscribed() {
            when(subscriptionRepository.existsByUserIdAndPlannerIdAndEnabledTrue(testUser.getId(), plannerId)).thenReturn(false);

            assertThat(subscriptionService.subscriptionOf(testUser.getId(), plannerId)).isEqualTo(Subscription.NOT_SUBSCRIBED);
        }

        @Test
        void subscriptionOf_WhenNotSubscribed_ReturnsNotSubscribed() {
            when(subscriptionRepository.existsByUserIdAndPlannerIdAndEnabledTrue(testUser.getId(), plannerId)).thenReturn(false);

            assertThat(subscriptionService.subscriptionOf(testUser.getId(), plannerId)).isEqualTo(Subscription.NOT_SUBSCRIBED);
        }
    }

    @Test
    void createSubscription_WhenCalled_InsertsOnlyIfAbsent() {
        subscriptionService.createSubscription(testUser.getId(), plannerId);

        verify(subscriptionRepository).insertIfAbsent(testUser.getId(), plannerId, NOW);
        verifyNoMoreInteractions(subscriptionRepository);
    }
}
