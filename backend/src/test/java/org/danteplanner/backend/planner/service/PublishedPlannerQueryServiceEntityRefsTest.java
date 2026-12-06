package org.danteplanner.backend.planner.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.planner.repository.CatalogFilters.EntityRef;
import org.danteplanner.backend.shared.entity.ContentEntityType;

import static org.assertj.core.api.Assertions.assertThat;

class PublishedPlannerQueryServiceEntityRefsTest {

    @Test
    void entityRefs_WhenTheFiltersIterateInReverseDeclarationOrder_FollowTheDeclarationOrder() {
        Map<ContentEntityType, List<String>> filters = new LinkedHashMap<>();
        filters.put(ContentEntityType.THEME_PACK, List.of("7"));
        filters.put(ContentEntityType.EGO_GIFT, List.of());
        filters.put(ContentEntityType.EGO, List.of("5"));
        filters.put(ContentEntityType.IDENTITY, List.of("1", "2"));

        assertThat(PublishedPlannerQueryService.entityRefs(filters, Integer::parseInt)).containsExactly(
                new EntityRef(ContentEntityType.IDENTITY, 1),
                new EntityRef(ContentEntityType.IDENTITY, 2),
                new EntityRef(ContentEntityType.EGO, 5),
                new EntityRef(ContentEntityType.THEME_PACK, 7));
    }
}
