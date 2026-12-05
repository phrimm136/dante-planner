package org.danteplanner.backend.moderation.api;

public interface ModerationAudit {

    void record(StaffMember actor, String targetUuid, ModerationActionType actionType,
            ModerationTargetType targetType, String reason);
}
