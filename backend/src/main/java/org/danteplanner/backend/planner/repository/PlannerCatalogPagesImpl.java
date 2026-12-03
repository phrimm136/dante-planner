package org.danteplanner.backend.planner.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Parameter;
import jakarta.persistence.Query;

import java.util.List;
import java.util.UUID;

class PlannerCatalogPagesImpl implements PlannerCatalogPages {

    private final EntityManager entityManager;

    PlannerCatalogPagesImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public List<UUID> pageIds(CatalogPageSql sql) {
        List<?> ids = bound(sql.idPage(), sql).getResultList();
        return ids.stream().map(id -> UUID.fromString((String) id)).toList();
    }

    @Override
    public long totalOf(CatalogPageSql sql) {
        return ((Number) bound(sql.count(), sql).getSingleResult()).longValue();
    }

    private Query bound(String statement, CatalogPageSql sql) {
        Query query = entityManager.createNativeQuery(statement);
        for (Parameter<?> parameter : query.getParameters()) {
            query.setParameter(parameter.getName(), sql.params().get(parameter.getName()));
        }
        return query;
    }
}
