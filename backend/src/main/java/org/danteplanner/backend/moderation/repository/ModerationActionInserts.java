package org.danteplanner.backend.moderation.repository;

import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.moderation.entity.ModerationAction;

public interface ModerationActionInserts {

    ModerationAction insert(StaffMember actor, ModerationAction.ModerationActionBuilder action);
}
