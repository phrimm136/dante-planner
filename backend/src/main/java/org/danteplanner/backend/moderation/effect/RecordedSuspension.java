package org.danteplanner.backend.moderation.effect;

import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.sse.SuspensionType;

@Parsed
public record RecordedSuspension(
        long actionId,
        String targetUuid,
        ModerationActionType actionType,
        SuspensionType type,
        String reason,
        int durationMinutes) {

    private static final int BAN_DURATION_MINUTES = 0;

    public static RecordedSuspension parse(ModerationAction action) {
        String targetUuid = Option.fromNullable(action.getTargetUuid())
                .orElseThrow(() -> new IllegalStateException(
                        "moderation action " + action.getId() + " names no target"));
        return switch (action.getActionType()) {
            case TIMEOUT -> new RecordedSuspension(action.getId(), targetUuid, ModerationActionType.TIMEOUT,
                    SuspensionType.TIMED_OUT, action.getReason(), requireDuration(action));
            case BAN -> new RecordedSuspension(action.getId(), targetUuid, ModerationActionType.BAN,
                    SuspensionType.BAN, action.getReason(), BAN_DURATION_MINUTES);
            case UNBAN, CLEAR_TIMEOUT, PROMOTE, DEMOTE, DELETE_PLANNER, DELETE_COMMENT, UNPUBLISH_PLANNER,
                    HIDE_FROM_RECOMMENDED, UNHIDE_FROM_RECOMMENDED -> throw new IllegalStateException(
                    "moderation action " + action.getId() + " is a " + action.getActionType()
                            + ", not a suspension");
        };
    }

    private static int requireDuration(ModerationAction action) {
        return Option.fromNullable(action.getDurationMinutes())
                .orElseThrow(() -> new IllegalStateException("timeout " + action.getId() + " carries no duration"));
    }
}
