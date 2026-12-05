package org.danteplanner.backend.moderation.service;

import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.api.ModerationAudit;
import org.danteplanner.backend.moderation.api.ModerationTargetType;
import org.danteplanner.backend.moderation.api.StaffMember;
import lombok.RequiredArgsConstructor;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.user.api.RestrictionReasonProvider;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * The moderation audit trail: single writer, and the restriction reasons read back off it.
 */
@Service
@RequiredArgsConstructor
public class ModerationAuditService implements ModerationAudit, RestrictionReasonProvider {

    private final ModerationActionRepository moderationActionRepository;

    /** A restriction change on an account, with the reason the moderator gave. */
    public sealed interface Suspension {

        String reason();

        /** Restricts the account for a number of minutes. */
        record Timeout(int durationMinutes, String reason) implements Suspension {
        }

        /** Ends a timeout early. */
        record ClearTimeout(String reason) implements Suspension {
        }

        /** Restricts the account until it is unbanned. */
        record Ban(String reason) implements Suspension {
        }

        /** Ends a ban. */
        record Unban(String reason) implements Suspension {
        }

        default ModerationActionType action() {
            return switch (this) {
                case Timeout timeout -> ModerationActionType.TIMEOUT;
                case ClearTimeout clear -> ModerationActionType.CLEAR_TIMEOUT;
                case Ban ban -> ModerationActionType.BAN;
                case Unban unban -> ModerationActionType.UNBAN;
            };
        }
    }

    public void record(StaffMember actor, String targetUuid, ModerationActionType actionType,
            ModerationTargetType targetType) {
        insert(actor, action(targetUuid, actionType, targetType));
    }

    @Override
    public void record(StaffMember actor, String targetUuid, ModerationActionType actionType,
            ModerationTargetType targetType, String reason) {
        insert(actor, action(targetUuid, actionType, targetType).reason(reason));
    }

    public long record(StaffMember actor, String targetUuid, Suspension suspension) {
        ModerationAction.ModerationActionBuilder action =
                action(targetUuid, suspension.action(), ModerationTargetType.USER).reason(suspension.reason());
        return insert(actor, switch (suspension) {
            case Suspension.Timeout timeout -> action.durationMinutes(timeout.durationMinutes());
            case Suspension.ClearTimeout clear -> action;
            case Suspension.Ban ban -> action;
            case Suspension.Unban unban -> action;
        }).getId();
    }

    private static ModerationAction.ModerationActionBuilder action(String targetUuid,
            ModerationActionType actionType, ModerationTargetType targetType) {
        return ModerationAction.builder()
                .targetUuid(targetUuid)
                .actionType(actionType)
                .targetType(targetType);
    }

    private ModerationAction insert(StaffMember actor, ModerationAction.ModerationActionBuilder action) {
        ModerationAction inserted = moderationActionRepository.insert(actor, action);
        FreshnessDeclarations.declare(new FreshnessScope.Global());
        return inserted;
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Option<String> latestBanReason(UUID targetPublicId) {
        return latestReason(targetPublicId, ModerationActionType.BAN);
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Option<String> latestTimeoutReason(UUID targetPublicId) {
        return latestReason(targetPublicId, ModerationActionType.TIMEOUT);
    }

    private Option<String> latestReason(UUID targetPublicId, ModerationActionType type) {
        return Option.from(moderationActionRepository
                        .findFirstByTargetUuidAndActionTypeOrderByCreatedAtDesc(targetPublicId.toString(), type))
                .map(ModerationAction::getReason);
    }
}
