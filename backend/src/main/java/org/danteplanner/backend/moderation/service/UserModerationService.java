package org.danteplanner.backend.moderation.service;

import org.danteplanner.backend.moderation.service.ModerationAuditService.Suspension;
import org.danteplanner.backend.moderation.service.ModerationPolicy.PermittedRestriction;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.service.DomainEventRecorder;
import org.danteplanner.backend.shared.restriction.Restriction;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.api.UserNotFoundException;
import org.danteplanner.backend.user.service.UserService;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Restrictions a moderator or admin places on a user account: timeout, ban, and their removal.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserModerationService {

    private final UserService userService;
    private final ModerationAuditService auditService;
    private final DomainEventRecorder eventRecorder;
    private final ModerationPolicy moderationPolicy;
    private final Clock clock;

    private record Restricted(User target, long actionId) {
    }

    /** The restriction a moderation command left on an account. */
    public record RestrictedAccount(
            String usernameSuffix,
            @Nullable Instant timeoutUntil,
            Restriction restriction) {
    }

    @Transactional
    public RestrictedAccount timeoutUser(Long actorId, Long targetId, int durationMinutes, String reason) {
        Instant until = timeoutUntil(durationMinutes);
        Restricted restricted = restrict(actorId, targetId, new Suspension.Timeout(durationMinutes, reason),
                target -> userService.timeOut(target, until));

        recordSuspension(restricted);

        log.info("User {} timed out until {} by moderator {}", targetId, until, actorId);
        return account(restricted.target(), restricted.target().getBannedAt(), until);
    }

    @Transactional
    public RestrictedAccount removeTimeout(Long actorId, Long targetId, String reason) {
        User restricted = restrict(actorId, targetId, new Suspension.ClearTimeout(reason),
                target -> userService.clearTimeout(target)).target();

        log.info("Timeout removed from user {} by moderator {} with reason: {}", targetId, actorId, reason);
        return account(restricted, restricted.getBannedAt(), null);
    }

    @Transactional
    public RestrictedAccount banUser(Long actorId, Long targetId, String reason) {
        Instant at = clock.instant();
        Restricted restricted = restrict(actorId, targetId, new Suspension.Ban(reason),
                target -> userService.ban(target, actorId, at));

        recordSuspension(restricted);

        log.info("User {} banned by admin {} with reason: {}", targetId, actorId, reason);
        return account(restricted.target(), at, restricted.target().getTimeoutUntil());
    }

    @Transactional
    public RestrictedAccount unbanUser(Long actorId, Long targetId, String reason) {
        User restricted = restrict(actorId, targetId, new Suspension.Unban(reason),
                target -> userService.unban(target)).target();

        log.info("User {} unbanned by admin {} with reason: {}", targetId, actorId, reason);
        return account(restricted, null, restricted.getTimeoutUntil());
    }

    @Transactional
    public RestrictedAccount timeoutUserBySuffix(Long actorId, String usernameSuffix, int durationMinutes, String reason) {
        return timeoutUser(actorId, targetIdBySuffix(usernameSuffix), durationMinutes, reason);
    }

    @Transactional
    public RestrictedAccount removeTimeoutBySuffix(Long actorId, String usernameSuffix, String reason) {
        return removeTimeout(actorId, targetIdBySuffix(usernameSuffix), reason);
    }

    @Transactional
    public RestrictedAccount banUserBySuffix(Long actorId, String usernameSuffix, String reason) {
        return banUser(actorId, targetIdBySuffix(usernameSuffix), reason);
    }

    @Transactional
    public RestrictedAccount unbanUserBySuffix(Long actorId, String usernameSuffix, String reason) {
        return unbanUser(actorId, targetIdBySuffix(usernameSuffix), reason);
    }

    private Restricted restrict(Long actorId, Long targetId, Suspension suspension, Consumer<User> command) {
        User actor = requireActive(actorId);
        PermittedRestriction permitted = moderationPolicy.requireCanRestrict(
                actor, requireActive(targetId), suspension.action());
        User target = permitted.target();

        command.accept(target);

        long actionId = auditService.record(actorId, target.getPublicId().toString(), suspension);

        return new Restricted(target, actionId);
    }

    private void recordSuspension(Restricted restricted) {
        eventRecorder.recordDomainEvent(DomainEventType.ACCOUNT_SUSPENDED, restricted.target().getPublicId(),
                Map.of("userId", restricted.target().getId(), "actionId", restricted.actionId()));
    }

    private RestrictedAccount account(User target, @Nullable Instant bannedAt, @Nullable Instant timeoutUntil) {
        return new RestrictedAccount(target.getUsernameSuffix(), timeoutUntil,
                Restriction.of(bannedAt, timeoutUntil, clock.instant()));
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
