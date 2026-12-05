package org.danteplanner.backend.moderation.repository;

import jakarta.persistence.EntityManager;

import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.moderation.entity.ModerationAction;

class ModerationActionInsertsImpl implements ModerationActionInserts {

    private final EntityManager entityManager;

    ModerationActionInsertsImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public ModerationAction insert(StaffMember actor, ModerationAction.ModerationActionBuilder action) {
        ModerationAction inserted = action.actorId(actor.userId()).build();
        entityManager.persist(inserted);
        return inserted;
    }
}
