package org.danteplanner.backend.planner.repository;

import org.danteplanner.backend.planner.dto.CatalogQuery;
import org.danteplanner.backend.planner.repository.CatalogFilters.EntityRef;
import org.danteplanner.backend.shared.failure.Option;
import org.springframework.data.domain.Pageable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public record CatalogPageSql(String idPage, String count, Map<String, Object> params) {

    private static final String FACET_ORDER = " ORDER BY d.first_published_at DESC, d.planner_id DESC";
    private static final String CATALOG_ORDER = " ORDER BY d.first_published_at DESC";

    public CatalogPageSql {
        params = Map.copyOf(params);
    }

    public sealed interface Driver {

        record ByCatalog() implements Driver {
        }

        record ByEntity(EntityRef first) implements Driver {
        }

        record ByKeyword(String first) implements Driver {
        }

        static Driver of(CatalogFilters filters) {
            if (filters.search() instanceof Option.Some<?>) {
                return new ByCatalog();
            }
            if (!filters.entities().isEmpty()) {
                return new ByEntity(filters.entities().getFirst());
            }
            if (!filters.keywords().isEmpty()) {
                return new ByKeyword(filters.keywords().getFirst());
            }
            return new ByCatalog();
        }
    }

    public static CatalogPageSql of(CatalogFilters filters, Pageable pageable) {
        return of(filters, pageable.getPageSize(), pageable.getOffset());
    }

    private static CatalogPageSql of(CatalogFilters filters, int size, long offset) {
        Map<String, Object> params = new LinkedHashMap<>();
        List<String> conditions = new ArrayList<>();
        Driver driver = Driver.of(filters);
        String from = switch (driver) {
            case Driver.ByCatalog byCatalog -> {
                conditions.addAll(catalogConditions(filters, "d", params));
                filters.search().ifSome(search -> {
                    params.put("title", search.booleanExpression());
                    conditions.add("MATCH (d.title) AGAINST (:title IN BOOLEAN MODE)");
                });
                conditions.addAll(entityExists(filters.entities(), 0, params));
                conditions.addAll(keywordExists(filters.keywords(), 0, params));
                yield "FROM planner_catalog d WHERE 1 = 1";
            }
            case Driver.ByEntity byEntity -> {
                params.put("e0type", byEntity.first().type().name());
                params.put("e0id", byEntity.first().id());
                conditions.add(catalogExists(filters, params));
                conditions.addAll(entityExists(filters.entities(), 1, params));
                conditions.addAll(keywordExists(filters.keywords(), 0, params));
                yield "FROM planner_entity_filter d WHERE d.entity_type = :e0type AND d.entity_id = :e0id";
            }
            case Driver.ByKeyword byKeyword -> {
                params.put("k0", byKeyword.first());
                conditions.add(catalogExists(filters, params));
                conditions.addAll(keywordExists(filters.keywords(), 1, params));
                yield "FROM planner_keyword_filter d WHERE d.keyword = :k0";
            }
        };
        String order = switch (driver) {
            case Driver.ByCatalog byCatalog -> CATALOG_ORDER;
            case Driver.ByEntity byEntity -> FACET_ORDER;
            case Driver.ByKeyword byKeyword -> FACET_ORDER;
        };
        String where = from + conditions.stream().map(condition -> " AND " + condition).collect(Collectors.joining());
        params.put("size", size);
        params.put("offset", offset);
        return new CatalogPageSql("SELECT BIN_TO_UUID(d.planner_id) " + where + order + " LIMIT :size OFFSET :offset",
                "SELECT COUNT(*) " + where, params);
    }

    private static List<String> catalogConditions(CatalogFilters filters, String alias, Map<String, Object> params) {
        List<String> conditions = new ArrayList<>();
        switch (filters.category()) {
            case CatalogQuery.TextFilter.Any any -> {
            }
            case CatalogQuery.TextFilter.Text text -> {
                params.put("category", text.value());
                conditions.add(alias + ".category = :category");
            }
        }
        if (filters.shelf() == CatalogQuery.Shelf.RECOMMENDED) {
            conditions.add(alias + ".recommended = TRUE");
        }
        return conditions;
    }

    private static String catalogExists(CatalogFilters filters, Map<String, Object> params) {
        return "EXISTS (SELECT /*+ NO_SEMIJOIN() */ 1 FROM planner_catalog c WHERE c.planner_id = d.planner_id"
                + catalogConditions(filters, "c", params).stream().map(condition -> " AND " + condition)
                        .collect(Collectors.joining())
                + ")";
    }

    private static List<String> entityExists(List<EntityRef> entities, int from, Map<String, Object> params) {
        List<String> conditions = new ArrayList<>();
        for (int n = from; n < entities.size(); n++) {
            params.put("e" + n + "type", entities.get(n).type().name());
            params.put("e" + n + "id", entities.get(n).id());
            conditions.add("EXISTS (SELECT /*+ NO_SEMIJOIN() */ 1 FROM planner_entity_filter e"
                    + " WHERE e.entity_type = :e" + n + "type AND e.entity_id = :e" + n + "id"
                    + " AND e.first_published_at = d.first_published_at AND e.planner_id = d.planner_id)");
        }
        return conditions;
    }

    private static List<String> keywordExists(List<String> keywords, int from, Map<String, Object> params) {
        List<String> conditions = new ArrayList<>();
        for (int n = from; n < keywords.size(); n++) {
            params.put("k" + n, keywords.get(n));
            conditions.add("EXISTS (SELECT /*+ NO_SEMIJOIN() */ 1 FROM planner_keyword_filter k"
                    + " WHERE k.keyword = :k" + n
                    + " AND k.first_published_at = d.first_published_at AND k.planner_id = d.planner_id)");
        }
        return conditions;
    }
}
