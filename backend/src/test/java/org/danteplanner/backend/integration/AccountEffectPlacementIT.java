package org.danteplanner.backend.integration;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.danteplanner.backend.support.ModerationActions;
import org.danteplanner.backend.support.AccountRestrictions;
import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.api.ModerationTargetType;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.moderation.service.UserModerationService;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.outbox.scheduler.DomainEventRelay;
import org.danteplanner.backend.shared.sse.ServerEventType;
import org.danteplanner.backend.shared.sse.SseEnvelope;
import org.danteplanner.backend.support.SseTopicRecorder;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.dto.UpdateUserSettingsRequest;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.service.UserSettingsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.danteplanner.backend.support.WireTypes.server;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "outbox.relay.grace=PT0S")
class AccountEffectPlacementIT extends ExclusiveDatabaseSupport {

    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(10);

    private static final int TIMEOUT_MINUTES = 30;

    @Autowired
    private UserModerationService moderationService;

    @Autowired
    private UserSettingsService userSettingsService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ModerationActionRepository moderationActionRepository;

    @Autowired
    private DomainEventRelay domainEventRelay;

    @Autowired
    @Qualifier("sseLocalRedisConnectionFactory")
    private RedisConnectionFactory sseConnectionFactory;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private User admin;
    private User target;
    private SseTopicRecorder recorder;

    @BeforeEach
    void setUp() {
        recorder = SseTopicRecorder.open(sseConnectionFactory, objectMapper);
        admin = TestDataFactory.createAdmin(userRepository, "account-effect-admin@example.com");
        target = TestDataFactory.createTestUser(userRepository, "account-effect-target@example.com");
    }

    @AfterEach
    void closeRecorder() {
        recorder.close();
    }

    @Test
    void suspension_WhenItCommits_LeavesADurableEvent() {
        moderationService.banUser(admin.getId(), target.getId(), "spam");

        assertThat(eventRows("ACCOUNT_SUSPENDED", target)).isEqualTo(1);
    }

    @Test
    void settingsSave_WhenItCommits_LeavesADurableEvent() {
        userSettingsService.updateSettings(target.getId(), new UpdateUserSettingsRequest(null, false, null, null));

        assertThat(eventRows("SETTINGS_CHANGED", target)).isEqualTo(1);
    }

    @Test
    void suspension_WhenTheTransactionRollsBack_LeavesNoEventAndNoNotice() {
        assertThatThrownBy(() -> transaction().execute(status -> {
            moderationService.timeoutUser(admin.getId(), target.getId(), TIMEOUT_MINUTES, "Repeated spam");
            throw new IllegalStateException("the suspension fails after recording its event");
        })).isInstanceOf(IllegalStateException.class)
                .hasMessage("the suspension fails after recording its event");

        assertThat(eventRows("ACCOUNT_SUSPENDED", target)).isZero();

        recorder.fence();
        assertThat(recorder.userEvents(target.getId(), SseEventType.ACCOUNT_SUSPENDED)).isEmpty();
    }

    @Test
    void suspension_WhenItCommits_DerivesExactlyOneNotice() {
        User moderator = TestDataFactory.createModerator(userRepository, "account-effect-moderator@example.com");

        moderationService.timeoutUser(moderator.getId(), target.getId(), TIMEOUT_MINUTES, "Repeated spam");

        recorder.awaitUserEvents(target.getId(), SseEventType.ACCOUNT_SUSPENDED, DELIVERY_TIMEOUT);
        recorder.fence();
        assertThat(recorder.userEvents(target.getId(), SseEventType.ACCOUNT_SUSPENDED))
                .extracting(SseEnvelope.Wire::payload)
                .containsExactly(Map.of(
                        "suspensionType", "TIMEOUT", "reason", "Repeated spam", "durationMinutes", TIMEOUT_MINUTES));
        assertThat(dispatchedAt("ACCOUNT_SUSPENDED", target)).isNotNull();
    }

    @Test
    void crashWindow_WhenTheEagerHopNeverRuns_TheRelayStillSendsTheNotice() {
        long actionId = transaction().execute(status -> {
            AccountRestrictions.ban(jdbcTemplate, target, Instant.now(), admin.getId());
            return recordAction(ModerationAction.builder().actionType(ModerationActionType.BAN).reason("spam"));
        });
        recordEventDirectly("ACCOUNT_SUSPENDED", target,
                "JSON_OBJECT('userId', " + target.getId() + ", 'actionId', " + actionId + ")");

        domainEventRelay.dispatchPendingEvents();

        recorder.awaitUserEvents(target.getId(), SseEventType.ACCOUNT_SUSPENDED, DELIVERY_TIMEOUT);
        recorder.fence();
        assertThat(recorder.userEvents(target.getId(), SseEventType.ACCOUNT_SUSPENDED))
                .extracting(wire -> (Object) ((Map<?, ?>) wire.payload()).get("suspensionType"))
                .containsExactly("BAN");
    }

    @Test
    void crashWindow_WhenTheEagerHopNeverRuns_TheRelayStillInvalidatesSettings() {
        recordEventDirectly("SETTINGS_CHANGED", target, "JSON_OBJECT('userId', " + target.getId() + ")");

        domainEventRelay.dispatchPendingEvents();

        recorder.awaitUserEvents(target.getId(), ServerEventType.SETTINGS_INVALIDATED, DELIVERY_TIMEOUT);
        recorder.fence();
        assertThat(recorder.userEvents(target.getId())).containsExactly(
                new SseEnvelope.Wire(server(ServerEventType.SETTINGS_INVALIDATED), target.getId(), null, null, null, null, null));
    }

    @Test
    void suspension_WhenLiftedBeforeDispatch_SendsNoNotice() {
        long actionId = transaction().execute(status -> {
            AccountRestrictions.timeOut(jdbcTemplate, target, Instant.now().plus(TIMEOUT_MINUTES, ChronoUnit.MINUTES));
            return recordAction(ModerationAction.builder()
                    .actionType(ModerationActionType.TIMEOUT)
                    .durationMinutes(TIMEOUT_MINUTES)
                    .reason("Repeated spam"));
        });
        recordEventDirectly("ACCOUNT_SUSPENDED", target,
                "JSON_OBJECT('userId', " + target.getId() + ", 'actionId', " + actionId + ")");
        AccountRestrictions.clearTimeout(jdbcTemplate, target);

        domainEventRelay.dispatchPendingEvents();

        recorder.fence();
        assertThat(recorder.userEvents(target.getId(), SseEventType.ACCOUNT_SUSPENDED)).isEmpty();
        assertThat(dispatchedAt("ACCOUNT_SUSPENDED", target))
                .as("a lifted suspension still ends dispatched rather than waiting for the relay forever")
                .isNotNull();
    }

    @Test
    void settingsSave_WhenItCommits_EveryPodDropsItsPreferencesCache() {
        userSettingsService.updateSettings(target.getId(), new UpdateUserSettingsRequest(null, false, null, null));

        recorder.awaitUserEvents(target.getId(), ServerEventType.SETTINGS_INVALIDATED, DELIVERY_TIMEOUT);
        recorder.fence();
        assertThat(recorder.userEvents(target.getId(), ServerEventType.SETTINGS_INVALIDATED)).hasSize(1);
    }

    private long recordAction(ModerationAction.ModerationActionBuilder action) {
        return ModerationActions.insert(entityManager, action
                .actorId(admin.getId())
                .targetUuid(target.getPublicId().toString())
                .targetType(ModerationTargetType.USER)
                .build()).getId();
    }

    private void recordEventDirectly(String eventType, User aggregate, String payloadExpression) {
        transaction().executeWithoutResult(status -> jdbcTemplate.update(
                "INSERT INTO domain_events (event_type, aggregate_id, payload, created_at) "
                        + "VALUES (?, UUID_TO_BIN(?), " + payloadExpression + ", DATE_SUB(NOW(6), INTERVAL 1 MINUTE))",
                eventType, aggregate.getPublicId().toString()));
    }

    private int eventRows(String eventType, User user) {
        TransactionTemplate readOnly = transaction();
        readOnly.setReadOnly(true);
        return readOnly.execute(status -> jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM domain_events WHERE event_type = ? AND aggregate_id = UUID_TO_BIN(?)",
                Integer.class, eventType, user.getPublicId().toString()));
    }

    private Timestamp dispatchedAt(String eventType, User user) {
        TransactionTemplate readOnly = transaction();
        readOnly.setReadOnly(true);
        return readOnly.execute(status -> jdbcTemplate.queryForObject(
                "SELECT dispatched_at FROM domain_events WHERE event_type = ? AND aggregate_id = UUID_TO_BIN(?)",
                Timestamp.class, eventType, user.getPublicId().toString()));
    }

    private TransactionTemplate transaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }
}
