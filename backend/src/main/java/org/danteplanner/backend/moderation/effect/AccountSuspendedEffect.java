package org.danteplanner.backend.moderation.effect;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.service.DomainEffectHandler;
import org.danteplanner.backend.shared.outbox.service.DomainEventPayloadReader;
import org.danteplanner.backend.shared.outbox.service.EffectPushQueue;
import org.danteplanner.backend.shared.restriction.Restriction;
import org.danteplanner.backend.shared.sse.SuspensionType;
import org.danteplanner.backend.user.api.UserSummary;
import org.danteplanner.backend.user.api.Users;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

@Component
@RequiredArgsConstructor
@Slf4j
public class AccountSuspendedEffect implements DomainEffectHandler {

    private final ModerationActionRepository moderationActionRepository;
    private final Users users;
    private final DomainEventPayloadReader payloads;
    private final Clock clock;

    @Override
    public DomainEventType type() {
        return DomainEventType.ACCOUNT_SUSPENDED;
    }

    @Override
    public void applyEffect(DomainEvent event, EffectPushQueue pushes) {
        long userId = payloads.requireId(event, "userId");
        long actionId = payloads.requireId(event, "actionId");
        RecordedSuspension recorded = RecordedSuspension.parse(requireAction(event, actionId));
        long latestActionIdOfKind = requireLatestOfKind(recorded).getId();

        switch (SuspensionNotice.of(recorded, users.findActiveById(userId), latestActionIdOfKind, clock.instant())) {
            case SuspensionNotice.InForce(SuspensionType type, String reason, int durationMinutes) -> {
                FreshnessDeclarations.declare(new FreshnessScope.User(userId));
                pushes.accountSuspended(userId, type, reason, durationMinutes);
            }
            case SuspensionNotice.TargetGone gone ->
                    log.info("User {} is gone before moderation action {} was announced", userId, actionId);
            case SuspensionNotice.Lifted lifted ->
                    log.info("Moderation action {} on user {} was lifted before it was announced", actionId, userId);
            case SuspensionNotice.Superseded superseded ->
                    log.info("Moderation action {} on user {} was superseded before it was announced",
                            actionId, userId);
        }
    }

    private ModerationAction requireAction(DomainEvent event, long actionId) {
        return Option.from(moderationActionRepository.findById(actionId))
                .orElseThrow(() -> new IllegalStateException(
                        "domain event " + event.getId() + " names moderation action " + actionId
                                + ", which does not exist"));
    }

    private ModerationAction requireLatestOfKind(RecordedSuspension recorded) {
        return Option.from(moderationActionRepository.findFirstByTargetUuidAndActionTypeOrderByCreatedAtDesc(
                        recorded.targetUuid(), recorded.actionType()))
                .orElseThrow(() -> new IllegalStateException(
                        "moderation action " + recorded.actionId() + " is missing from its target's "
                                + recorded.actionType() + " history"));
    }

    sealed interface SuspensionNotice {

        record InForce(SuspensionType type, String reason, int durationMinutes) implements SuspensionNotice {
        }

        record TargetGone() implements SuspensionNotice {
        }

        record Lifted() implements SuspensionNotice {
        }

        record Superseded() implements SuspensionNotice {
        }

        static SuspensionNotice of(RecordedSuspension recorded, Option<UserSummary> target,
                long latestActionIdOfKind, Instant now) {
            return target.fold(found -> ofActive(recorded, found.restriction(now), latestActionIdOfKind),
                    TargetGone::new);
        }

        private static SuspensionNotice ofActive(RecordedSuspension recorded, Restriction restriction,
                long latestActionIdOfKind) {
            return !imposes(recorded.type(), restriction) ? new Lifted()
                    : latestActionIdOfKind != recorded.actionId() ? new Superseded()
                    : new InForce(recorded.type(), recorded.reason(), recorded.durationMinutes());
        }

        private static boolean imposes(SuspensionType type, Restriction restriction) {
            return switch (type) {
                case BAN -> restriction instanceof Restriction.Banned;
                case TIMED_OUT -> restriction instanceof Restriction.TimedOut;
            };
        }
    }
}
