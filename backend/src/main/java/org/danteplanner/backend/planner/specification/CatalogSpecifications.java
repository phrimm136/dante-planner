package org.danteplanner.backend.planner.specification;

import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.danteplanner.backend.planner.dto.TitleSearch;
import org.danteplanner.backend.shared.entity.ContentEntityType;
import org.danteplanner.backend.planner.entity.PlannerCatalog;
import org.danteplanner.backend.planner.entity.PlannerEntityFilter;
import org.danteplanner.backend.planner.entity.PlannerKeywordFilter;
import org.springframework.data.jpa.domain.Specification;

public final class CatalogSpecifications {

    private CatalogSpecifications() {
    }

    public static Specification<PlannerCatalog> hasCategory(String category) {
        return (root, query, cb) -> cb.equal(root.get("category"), category);
    }

    public static Specification<PlannerCatalog> isRecommended() {
        return (root, query, cb) -> cb.isTrue(root.get("recommended"));
    }

    /**
     * Matches the title only: a title matches when it holds every word of the search.
     */
    public static Specification<PlannerCatalog> matchesTitle(TitleSearch.Searchable search) {
        return (root, query, cb) -> cb.greaterThan(
                cb.function("match_against", Double.class,
                        root.get("title"), cb.literal(search.booleanExpression())),
                0.0);
    }

    public static Specification<PlannerCatalog> hasKeyword(String keyword) {
        return (root, query, cb) -> keywordExists(root, query, cb, keyword);
    }

    public static Specification<PlannerCatalog> containsEntity(ContentEntityType entityType, Integer entityId) {
        return (root, query, cb) -> {
            Subquery<Integer> subquery = query.subquery(Integer.class);
            Root<PlannerEntityFilter> f = subquery.from(PlannerEntityFilter.class);
            subquery.select(cb.literal(1));
            subquery.where(cb.and(
                    cb.equal(f.get("entityType"), entityType),
                    cb.equal(f.get("entityId"), entityId),
                    cb.equal(f.get("plannerId"), root.get("plannerId"))
            ));
            return cb.exists(subquery);
        };
    }

    private static jakarta.persistence.criteria.Predicate keywordExists(
            Root<PlannerCatalog> root,
            jakarta.persistence.criteria.CommonAbstractCriteria query,
            jakarta.persistence.criteria.CriteriaBuilder cb,
            String keyword) {
        Subquery<Integer> subquery = query.subquery(Integer.class);
        Root<PlannerKeywordFilter> f = subquery.from(PlannerKeywordFilter.class);
        subquery.select(cb.literal(1));
        subquery.where(cb.and(
                cb.equal(f.get("keyword"), keyword),
                cb.equal(f.get("plannerId"), root.get("plannerId"))
        ));
        return cb.exists(subquery);
    }
}
