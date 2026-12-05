package org.danteplanner.backend.moderation.service;

import org.danteplanner.backend.moderation.service.ModerationAuditService.Suspension;
import org.danteplanner.backend.moderation.api.StaffMember;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.service.DomainEventRecorder;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.restriction.Restriction;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.ActorAndTarget;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.api.UserNotFoundException;
import org.danteplanner.backend.user.service.UserService;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * Restrictions a moderator or admin places on a user account: timeout, ban, and their removal.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserModerationService {

    private final UserService userService;
    private final AccountLocks accountLocks;
    private final ModerationAuditService auditService;
    private final DomainEventRecorder eventRecorder;
    private final ModerationPolicy moderationPolicy;
    private final Clock clock;

    /** The restriction a moderation command left on an account. */
    public record RestrictedAccount(
            String usernameSuffix,
            @Nullable Instant timeoutUntil,
            Restriction restriction) {
    }

    @FunctionalInterface
    private interface RestrictionCommand {

        RestrictedAccount apply(StaffMember actor, OwnedAccount target, User row);
    }

    private enum Lift {
        LIFT,
        ALREADY_LIFTED;

        private static Lift of(Option<Instant> restriction) {
            return restriction.fold(imposed -> LIFT, () -> ALREADY_LIFTED);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RestrictedAccount timeoutUser(Long actorId, Long targetId, int durationMinutes, String reason) {
        Instant until = timeoutUntil(durationMinutes);
        Suspension suspension = new Suspension.Timeout(durationMinutes, reason);
        return restrict(actorId, targetId, suspension, (actor, target, row) -> {
            userService.timeOut(target, until);
            recordSuspension(row, auditService.record(actor, row.getPublicId().toString(), suspension));
            log.info("User {} timed out until {} by moderator {}", targetId, until, actorId);
            return account(row, target.bannedAt(), new Option.Some<>(until));
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RestrictedAccount removeTimeout(Long actorId, Long targetId, String reason) {
        Suspension suspension = new Suspension.ClearTimeout(reason);
        return restrict(actorId, targetId, suspension, (actor, target, row) -> {
            switch (Lift.of(target.timeoutUntil().filter(clock.instant()::isBefore))) {
                case LIFT -> {
                    userService.clearTimeout(target);
                    auditService.record(actor, row.getPublicId().toString(), suspension);
                    log.info("Timeout removed from user {} by moderator {} with reason: {}", targetId, actorId, reason);
                }
                case ALREADY_LIFTED -> log.info("User {} has no timeout for moderator {} to remove", targetId, actorId);
            }
            return account(row, target.bannedAt(), new Option.None<>());
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RestrictedAccount banUser(Long actorId, Long targetId, String reason) {
        Instant at = clock.instant();
        Suspension suspension = new Suspension.Ban(reason);
        return restrict(actorId, targetId, suspension, (actor, target, row) -> {
            userService.ban(actor.held(), target, at);
            recordSuspension(row, auditService.record(actor, row.getPublicId().toString(), suspension));
            log.info("User {} banned by admin {} with reason: {}", targetId, actorId, reason);
            return account(row, new Option.Some<>(at), target.timeoutUntil());
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RestrictedAccount unbanUser(Long actorId, Long targetId, String reason) {
        Suspension suspension = new Suspension.Unban(reason);
        return restrict(actorId, targetId, suspension, (actor, target, row) -> {
            switch (Lift.of(target.bannedAt())) {
                case LIFT -> {
                    userService.unban(target);
                    auditService.record(actor, row.getPublicId().toString(), suspension);
                    log.info("User {} unbanned by admin {} with reason: {}", targetId, actorId, reason);
                }
                case ALREADY_LIFTED -> log.info("User {} has no ban for admin {} to lift", targetId, actorId);
            }
            return account(row, new Option.None<>(), target.timeoutUntil());
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RestrictedAccount timeoutUserBySuffix(Long actorId, String usernameSuffix, int durationMinutes, String reason) {
        return timeoutUser(actorId, targetIdBySuffix(usernameSuffix), durationMinutes, reason);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RestrictedAccount removeTimeoutBySuffix(Long actorId, String usernameSuffix, String reason) {
        return removeTimeout(actorId, targetIdBySuffix(usernameSuffix), reason);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RestrictedAccount banUserBySuffix(Long actorId, String usernameSuffix, String reason) {
        return banUser(actorId, targetIdBySuffix(usernameSuffix), reason);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RestrictedAccount unbanUserBySuffix(Long actorId, String usernameSuffix, String reason) {
        return unbanUser(actorId, targetIdBySuffix(usernameSuffix), reason);
    }

    private RestrictedAccount restrict(Long actorId, Long targetId, Suspension suspension,
            RestrictionCommand command) {
        ActorAndTarget locked = accountLocks.lockActorAndTarget(actorId, targetId);
        StaffMember actor = moderationPolicy.requireActor(locked.actor(), suspension.action());
        OwnedAccount found = locked.target().orElseThrow(() -> new UserNotFoundException(targetId));
        OwnedAccount target = moderationPolicy.requireCanRestrict(actor, found, suspension.action());
        return command.apply(actor, target, requireActive(targetId));
    }

    private void recordSuspension(User target, long actionId) {
        eventRecorder.recordDomainEvent(DomainEventType.ACCOUNT_SUSPENDED, target.getPublicId(),
                Map.of("userId", target.getId(), "actionId", actionId));
    }

    private RestrictedAccount account(User target, Option<Instant> bannedAt, Option<Instant> timeoutUntil) {
        @Nullable Instant until = timeoutUntil.stream().findFirst().orElse(null);
        return new RestrictedAccount(target.getUsernameSuffix(), until,
                Restriction.ofFacts(bannedAt, timeoutUntil, clock.instant()));
    }

    private Instant timeoutUntil(int durationMinutes) {
        return clock.instant().plus(durationMinutes, ChronoUnit.MINUTES);
    }

    private User requireActive(Long userId) {
        return userService.findActiveById(userId).value()
                .orElseThrow(() -> new UserNotFoundException(userId));
    }

    private Long targetIdBySuffix(String usernameSuffix) {
        return userService.findActiveBySuffix(usernameSuffix).getId();
    }
}
