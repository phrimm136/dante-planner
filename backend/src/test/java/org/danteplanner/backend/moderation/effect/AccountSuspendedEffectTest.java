package org.danteplanner.backend.moderation.effect;

import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.api.ModerationTargetType;
import org.danteplanner.backend.moderation.effect.AccountSuspendedEffect.SuspensionNotice;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.service.DomainEventPayloadReader;
import org.danteplanner.backend.shared.outbox.service.EffectPushQueue;
import org.danteplanner.backend.shared.sse.SseChannel;
import org.danteplanner.backend.shared.sse.SseEnvelope;
import org.danteplanner.backend.shared.sse.SsePublisher;
import org.danteplanner.backend.shared.sse.SuspensionType;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.RecordingSseChannelSender;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.TestJsonMappers;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.api.UserSummary;
import org.danteplanner.backend.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import org.jspecify.annotations.Nullable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.danteplanner.backend.support.WireTypes.client;

@ExtendWith(MockitoExtension.class)
class AccountSuspendedEffectTest {

    private static final Instant NOW = Instant.parse("2026-12-03T10:00:00Z");
    private static final long ACTION_ID = 41L;
    private static final long LATER_ACTION_ID = 42L;
    private static final int TIMEOUT_MINUTES = 30;
    private static final String REASON = "Repeated spam";

    @Mock
    private ModerationActionRepository moderationActionRepository;

    private final FakeUsers users = new FakeUsers();

    private final RecordingSseChannelSender sseChannel = new RecordingSseChannelSender();

    private final SsePublisher ssePublisher =
            new SsePublisher(sseChannel, TestJsonMappers.springDefaults(), new SimpleMeterRegistry());

    private AccountSuspendedEffect effect;

    @BeforeEach
    void setUp() {
        effect = new AccountSuspendedEffect(moderationActionRepository, users,
                new DomainEventPayloadReader(new ObjectMapper()), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @MethodSource("noticeTable")
    void noticeDecision_WhenEvaluated_FollowsTheTable(RecordedSuspension recorded, Option<UserSummary> target,
            long latestActionIdOfKind, SuspensionNotice expected) {
        assertThat(SuspensionNotice.of(recorded, target, latestActionIdOfKind, NOW))
                .isEqualTo(expected);
    }

    static Stream<Arguments> noticeTable() {
        RecordedSuspension timeout = RecordedSuspension.parse(timeoutAction());
        RecordedSuspension ban = RecordedSuspension.parse(banAction());
        return Stream.of(
                Arguments.of(Named.of("timeout, timed out", timeout), target(null, NOW.plusSeconds(600)),
                        ACTION_ID, new SuspensionNotice.InForce(SuspensionType.TIMED_OUT, REASON, TIMEOUT_MINUTES)),
                Arguments.of(Named.of("ban, banned", ban), target(NOW.minusSeconds(60), null),
                        ACTION_ID, new SuspensionNotice.InForce(SuspensionType.BAN, REASON, 0)),
                Arguments.of(Named.of("timeout, account gone", timeout), new Option.None<UserSummary>(),
                        ACTION_ID, new SuspensionNotice.TargetGone()),
                Arguments.of(Named.of("timeout, active", timeout), target(null, null),
                        ACTION_ID, new SuspensionNotice.Lifted()),
                Arguments.of(Named.of("timeout, banned", timeout), target(NOW.minusSeconds(60), NOW.plusSeconds(600)),
                        ACTION_ID, new SuspensionNotice.Lifted()),
                Arguments.of(Named.of("ban, timed out", ban), target(null, NOW.plusSeconds(600)),
                        ACTION_ID, new SuspensionNotice.Lifted()),
                Arguments.of(Named.of("timeout, a later timeout", timeout), target(null, NOW.plusSeconds(600)),
                        LATER_ACTION_ID, new SuspensionNotice.Superseded()));
    }

    @Test
    void noticeDecision_WhenTheTimeoutExpiredBeforeDispatch_IsLifted() {
        assertThat(SuspensionNotice.of(RecordedSuspension.parse(timeoutAction()), target(null, NOW),
                ACTION_ID, NOW))
                .isEqualTo(new SuspensionNotice.Lifted());
    }

    @ParameterizedTest
    @MethodSource("notSuspensions")
    void recordedSuspension_WhenTheActionIsNotASuspension_Throws(ModerationAction action, String refusal) {
        assertThatThrownBy(() -> RecordedSuspension.parse(action))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(refusal);
    }

    static Stream<Arguments> notSuspensions() {
        return Stream.of(
                Arguments.of(Named.of("an unban", action(ModerationAction.builder()
                        .actionType(ModerationActionType.UNBAN).targetUuid(UUID.randomUUID().toString()))),
                        "moderation action 41 is a UNBAN, not a suspension"),
                Arguments.of(Named.of("a timeout with no duration", action(ModerationAction.builder()
                        .actionType(ModerationActionType.TIMEOUT).targetUuid(UUID.randomUUID().toString()))),
                        "timeout 41 carries no duration"),
                Arguments.of(Named.of("a ban with no target", action(ModerationAction.builder()
                        .actionType(ModerationActionType.BAN))),
                        "moderation action 41 names no target"));
    }

    @Test
    void suspensionArm_WhenItPushes_DeclaresTheUsersScope() {
        User timedOut = givenATimedOutUser();
        givenTheAction(timeoutAction(timedOut), ACTION_ID);

        FreshnessDeclarations.begin();
        try {
            applyAndFlush(timedOut);

            assertThat(FreshnessDeclarations.declaration().scopes()).containsExactly(new FreshnessScope.User(timedOut.getId()));
        } finally {
            FreshnessDeclarations.clear();
        }
        assertThat(sseChannel.envelopes(SseChannel.USER)).containsExactly(new SseEnvelope.Wire(
                client(SseEventType.ACCOUNT_SUSPENDED), timedOut.getId(), null, null, null, Map.of(
                        "suspensionType", "TIMEOUT", "reason", REASON, "durationMinutes", TIMEOUT_MINUTES), null));
    }

    @Test
    void suspensionArm_WhenTheNoticeIsNotInForce_DeclaresNothing() {
        User active = users.add(TestDataFactory.unsavedUser(UserRole.NORMAL));
        givenTheAction(timeoutAction(active), ACTION_ID);

        FreshnessDeclarations.begin();
        try {
            applyAndFlush(active);

            assertThat(FreshnessDeclarations.declaration().scopes()).isEmpty();
        } finally {
            FreshnessDeclarations.clear();
        }
    }

    @Test
    void suspension_WhenLiftedBeforeDispatch_SendsNoNotice() {
        User lifted = users.add(TestDataFactory.unsavedUser(UserRole.NORMAL));
        givenTheAction(timeoutAction(lifted), ACTION_ID);

        applyAndFlush(lifted);

        assertThat(sseChannel.attempts()).isEmpty();
    }

    @Test
    void applyEffect_WhenTheActionRowIsMissing_Throws() {
        User timedOut = givenATimedOutUser();
        when(moderationActionRepository.findById(ACTION_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> effect.applyEffect(event(timedOut), new EffectPushQueue(ssePublisher)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageEndingWith("names moderation action 41, which does not exist");
    }

    @Test
    void applyEffect_WhenTheActionIsMissingFromItsTargetsHistory_Throws() {
        User timedOut = givenATimedOutUser();
        ModerationAction action = timeoutAction(timedOut);
        when(moderationActionRepository.findById(ACTION_ID)).thenReturn(Optional.of(action));
        when(moderationActionRepository.findFirstByTargetUuidAndActionTypeOrderByCreatedAtDesc(
                action.getTargetUuid(), action.getActionType())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> effect.applyEffect(event(timedOut), new EffectPushQueue(ssePublisher)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("moderation action 41 is missing from its target's TIMEOUT history");
    }

    @Test
    void type_WhenAsked_IsAccountSuspended() {
        assertThat(effect.type()).isEqualTo(DomainEventType.ACCOUNT_SUSPENDED);
    }

    private User givenATimedOutUser() {
        User user = TestDataFactory.unsavedUser(UserRole.NORMAL);
        TestDataFactory.timeOut(user, NOW.plus(Duration.ofMinutes(TIMEOUT_MINUTES)));
        return users.add(user);
    }

    private void givenTheAction(ModerationAction action, long latestActionIdOfKind) {
        when(moderationActionRepository.findById(ACTION_ID)).thenReturn(Optional.of(action));
        ModerationAction latest = ModerationAction.builder().build();
        ReflectionTestUtils.setField(latest, "id", latestActionIdOfKind);
        when(moderationActionRepository.findFirstByTargetUuidAndActionTypeOrderByCreatedAtDesc(
                action.getTargetUuid(), action.getActionType())).thenReturn(Optional.of(latest));
    }

    private void applyAndFlush(User target) {
        EffectPushQueue pushes = new EffectPushQueue(ssePublisher);
        effect.applyEffect(event(target), pushes);
        pushes.flush();
    }

    private static DomainEvent event(User target) {
        return DomainEvent.of(DomainEventType.ACCOUNT_SUSPENDED, target.getPublicId(),
                "{\"userId\":" + target.getId() + ",\"actionId\":" + ACTION_ID + "}");
    }

    private static Option<UserSummary> target(@Nullable Instant bannedAt, @Nullable Instant timeoutUntil) {
        return new Option.Some<>(new UserSummary(7L, UUID.randomUUID(), "target@example.com", "W_CORP", "tgt01",
                UserRole.NORMAL, false, bannedAt, timeoutUntil));
    }

    private static ModerationAction timeoutAction() {
        return action(ModerationAction.builder()
                .actionType(ModerationActionType.TIMEOUT)
                .targetUuid(UUID.randomUUID().toString())
                .durationMinutes(TIMEOUT_MINUTES)
                .reason(REASON));
    }

    private static ModerationAction timeoutAction(User target) {
        return action(ModerationAction.builder()
                .actionType(ModerationActionType.TIMEOUT)
                .targetUuid(target.getPublicId().toString())
                .durationMinutes(TIMEOUT_MINUTES)
                .reason(REASON));
    }

    private static ModerationAction banAction() {
        return action(ModerationAction.builder()
                .actionType(ModerationActionType.BAN)
                .targetUuid(UUID.randomUUID().toString())
                .reason(REASON));
    }

    private static ModerationAction action(ModerationAction.ModerationActionBuilder builder) {
        ModerationAction action = builder.actorId(1L).targetType(ModerationTargetType.USER).build();
        ReflectionTestUtils.setField(action, "id", ACTION_ID);
        return action;
    }
}
