package org.danteplanner.backend.planner.dto;

import org.danteplanner.backend.shared.entity.ContentEntityType;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public record CatalogQuery(
        Shelf shelf,
        TextFilter category,
        TextFilter searchTerm,
        List<String> keywords,
        Map<ContentEntityType, List<String>> entityFilters) {

    public CatalogQuery {
        keywords = List.copyOf(keywords);
        entityFilters = Map.copyOf(nonEmpty(entityFilters));
    }

    public enum Shelf {
        ALL_PUBLISHED,
        RECOMMENDED
    }

    public sealed interface TextFilter {

        record Any() implements TextFilter {
        }

        record Text(String value) implements TextFilter {
        }

        static TextFilter exactly(@Nullable String supplied) {
            return supplied == null ? new Any() : new Text(supplied);
        }

        static TextFilter nonBlank(@Nullable String supplied) {
            return supplied == null || supplied.isBlank() ? new Any() : new Text(supplied.trim());
        }
    }

    private static Map<ContentEntityType, List<String>> nonEmpty(Map<ContentEntityType, List<String>> filters) {
        return filters.entrySet().stream()
                .filter(filter -> !filter.getValue().isEmpty())
                .collect(Collectors.toMap(Map.Entry::getKey, filter -> List.copyOf(filter.getValue())));
    }
}
