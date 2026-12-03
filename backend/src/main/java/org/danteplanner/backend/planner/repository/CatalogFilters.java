package org.danteplanner.backend.planner.repository;

import org.danteplanner.backend.planner.dto.CatalogQuery;
import org.danteplanner.backend.planner.dto.TitleSearch;
import org.danteplanner.backend.planner.entity.PlannerKeywords;
import org.danteplanner.backend.shared.entity.ContentEntityType;
import org.danteplanner.backend.shared.failure.Option;

import java.util.List;

public record CatalogFilters(
        CatalogQuery.Shelf shelf,
        Option<String> category,
        Option<TitleSearch.Searchable> search,
        List<String> keywords,
        List<EntityRef> entities) {

    public CatalogFilters {
        keywords = List.copyOf(keywords);
        entities = List.copyOf(entities);
    }

    public record EntityRef(ContentEntityType type, int id) {
    }

    public static CatalogFilters of(CatalogQuery query, Option<TitleSearch.Searchable> search,
            List<EntityRef> entities) {
        Option<String> category = switch (query.category()) {
            case CatalogQuery.TextFilter.Any any -> new Option.None<>();
            case CatalogQuery.TextFilter.Text text -> new Option.Some<>(text.value());
        };
        return new CatalogFilters(query.shelf(), category, search,
                query.keywords().stream().map(PlannerKeywords::filterKeyword).toList(), entities);
    }
}
