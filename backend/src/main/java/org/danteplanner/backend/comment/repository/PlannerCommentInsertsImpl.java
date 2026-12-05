package org.danteplanner.backend.comment.repository;

import jakarta.persistence.EntityManager;

import org.springframework.util.Assert;

import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;

class PlannerCommentInsertsImpl implements PlannerCommentInserts {

    private final EntityManager entityManager;

    PlannerCommentInsertsImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public PlannerComment insert(UnrestrictedMember author, PlannerComment comment) {
        Assert.isNull(comment.getId(), "insert() takes new rows only");
        Assert.isTrue(comment.getUserId() == author.userId(), "a comment is inserted only by its own author");
        entityManager.persist(comment);
        return comment;
    }
}
