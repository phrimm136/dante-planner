package org.danteplanner.backend.support;

import jakarta.persistence.EntityManager;

import org.danteplanner.backend.moderation.entity.ModerationAction;

public final class ModerationActions {

    private ModerationActions() {
    }

    public static ModerationAction insert(EntityManager entityManager, ModerationAction action) {
        entityManager.persist(action);
        return action;
    }
}
