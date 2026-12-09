package org.danteplanner.backend.integration;

import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.StoredComments;
import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.notification.api.NotificationType;
import org.danteplanner.backend.notification.entity.Notification;
import org.danteplanner.backend.notification.repository.NotificationRepository;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.shared.outbox.scheduler.DomainEventRelay;
import org.danteplanner.backend.shared.outbox.service.DomainEventDispatcher;
import org.danteplanner.backend.shared.outbox.service.DomainEventLeases;
import org.danteplanner.backend.shared.outbox.service.DomainEventLeases.Attempt;
import org.danteplanner.backend.shared.outbox.service.DomainEventLeases.LeaseOutcome;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "outbox.relay.grace=PT0S")
class DomainEventLeaseIT extends ExclusiveDatabaseSupport {

    @Autowired
    private DomainEventRelay relay;

    @Autowired
    private DomainEventDispatcher dispatcher;

    @Autowired
    private DomainEventLeases leases;

    @Autowired
    private Clock clock;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerCommentRepository commentRepository;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private User owner;
    private User commenter;
    private StoredPlanner planner;

    @BeforeEach
    void setUp() {
        owner = TestDataFactory.createTestUser(userRepository, "lease-owner@example.com");
        commenter = TestDataFactory.createTestUser(userRepository, "lease-commenter@example.com");
        planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
    }

    @Test
    void relay_WhenTheHolderDiedAndItsLeaseExpired_DerivesTheEffectOnce() {
        long eventId = dispatchableEvent();
        assertThat(leases.take(eventId))
                .isInstanceOfSatisfying(LeaseOutcome.Taken.class, taken ->
                        assertThat(taken.attempt()).isEqualTo(new Attempt.Spare(1)));

        relay.dispatchPendingEvents();

        assertThat(notificationsFor(owner))
                .as("a live lease keeps the relay off the event its holder may still be dispatching")
                .isEmpty();
        assertThat(row(eventId))
                .containsEntry("attempts", 1)
                .containsEntry("dispatched_at", null);

        transaction().executeWithoutResult(status -> jdbcTemplate.update(
                "UPDATE domain_events SET leased_until = DATE_SUB(NOW(6), INTERVAL 1 SECOND) WHERE id = ?",
                eventId));
        relay.dispatchPendingEvents();

        assertThat(notificationsFor(owner))
                .as("a holder that died delays its event by the lease; it does not lose it")
                .extracting(Notification::getNotificationType)
                .containsExactly(NotificationType.COMMENT_RECEIVED);
        assertThat(row(eventId)).containsEntry("attempts", 2);
        assertThat(row(eventId).get("dispatched_at")).isNotNull();
    }

    @Test
    void relay_WhenTheArmThrew_RetriesOnTheNextRunWithoutWaitingForExpiry() {
        long eventId = undispatchableEvent();

        relay.dispatchPendingEvents();

        assertThat(row(eventId))
                .as("the failed dispatch releases its lease, so the event is free again at once")
                .containsEntry("attempts", 1)
                .containsEntry("dispatched_at", null)
                .containsEntry("leased_until", null);

        PlannerComment comment = liveComment();
        transaction().executeWithoutResult(status -> jdbcTemplate.update(
                "UPDATE domain_events SET payload = JSON_OBJECT('commentId', ?) WHERE id = ?",
                comment.getId(), eventId));
        relay.dispatchPendingEvents();

        assertThat(notificationsFor(owner)).hasSize(1);
        assertThat(row(eventId)).containsEntry("attempts", 2);
        assertThat(row(eventId).get("dispatched_at")).isNotNull();
    }

    @Test
    void pendingEventIds_WhenALeaseIsLive_SkipsThatEventAndKeepsAnExpiredOne() {
        long leased = undispatchableEvent();
        long expired = undispatchableEvent();
        transaction().executeWithoutResult(status -> {
            jdbcTemplate.update(
                    "UPDATE domain_events SET leased_until = DATE_ADD(NOW(6), INTERVAL 30 SECOND) WHERE id = ?",
                    leased);
            jdbcTemplate.update(
                    "UPDATE domain_events SET leased_until = DATE_SUB(NOW(6), INTERVAL 1 SECOND) WHERE id = ?",
                    expired);
        });

        List<Long> pending = dispatcher.pendingEventIds(clock.instant(), 500);

        assertThat(pending)
                .as("the scan offers an event only once nobody holds its lease")
                .contains(expired)
                .doesNotContain(leased);
    }

    private PlannerComment liveComment() {
        return StoredComments.save(transactionManager, commentRepository, jdbcTemplate,
                new PlannerComment(planner.id(), commenter.getId(), null, 0), "A leased comment");
    }

    private long dispatchableEvent() {
        Long commentId = liveComment().getId();
        return transaction().execute(status -> {
            jdbcTemplate.update("""
                    INSERT INTO domain_events (event_type, aggregate_id, payload, created_at)
                    VALUES ('COMMENT_RECEIVED', UUID_TO_BIN(?), JSON_OBJECT('commentId', ?),
                            DATE_SUB(NOW(6), INTERVAL 1 MINUTE))
                    """,
                    planner.id().toString(), commentId);
            return jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        });
    }

    private long undispatchableEvent() {
        return transaction().execute(status -> {
            jdbcTemplate.update("""
                    INSERT INTO domain_events (event_type, aggregate_id, payload, created_at)
                    VALUES ('COMMENT_RECEIVED', UUID_TO_BIN(?), JSON_OBJECT(),
                            DATE_SUB(NOW(6), INTERVAL 1 MINUTE))
                    """,
                    planner.id().toString());
            return jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        });
    }

    private Map<String, Object> row(long eventId) {
        return transaction().execute(status -> jdbcTemplate.queryForMap(
                "SELECT attempts, dispatched_at, leased_until FROM domain_events WHERE id = ?", eventId));
    }

    private TransactionTemplate transaction() {
        return new TransactionTemplate(transactionManager);
    }

    private List<Notification> notificationsFor(User recipient) {
        return notificationRepository
                .findByUserIdAndReadAtIsNullOrderByCreatedAtDesc(recipient.getId(), PageRequest.of(0, 10))
                .getContent();
    }
}
