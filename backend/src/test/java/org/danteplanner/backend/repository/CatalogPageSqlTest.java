package org.danteplanner.backend.repository;

import org.danteplanner.backend.planner.dto.CatalogQuery.Shelf;
import org.danteplanner.backend.planner.dto.CatalogQuery.TextFilter;
import org.danteplanner.backend.planner.dto.TitleSearch;
import org.danteplanner.backend.planner.repository.CatalogFilters;
import org.danteplanner.backend.planner.repository.CatalogFilters.EntityRef;
import org.danteplanner.backend.planner.repository.CatalogPageSql;
import org.danteplanner.backend.planner.repository.CatalogPageSql.Driver;
import org.danteplanner.backend.shared.entity.ContentEntityType;
import org.danteplanner.backend.shared.failure.Option;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

class CatalogPageSqlTest {

    private static final EntityRef IDENTITY = new EntityRef(ContentEntityType.IDENTITY, 10101);
    private static final EntityRef GIFT = new EntityRef(ContentEntityType.EGO_GIFT, 9001);
    private static final TitleSearch.Searchable BLEED = new TitleSearch.Searchable("+\"bleed\"");

    private static CatalogFilters filters(Shelf shelf, TextFilter category, Option<TitleSearch.Searchable> search,
            List<String> keywords, List<EntityRef> entities) {
        return new CatalogFilters(shelf, category, search, keywords, entities);
    }

    private static CatalogFilters browse() {
        return filters(Shelf.ALL_PUBLISHED, new TextFilter.Any(), new Option.None<>(), List.of(), List.of());
    }

    @Test
    void driver_WhenNoFacetAndNoSearch_DrivesFromTheCatalog() {
        assertThat(Driver.of(browse())).isEqualTo(new Driver.ByCatalog());
    }

    @Test
    void driver_WhenASearchMeetsFacets_DrivesFromTheCatalog() {
        assertThat(Driver.of(filters(Shelf.ALL_PUBLISHED, new TextFilter.Any(), new Option.Some<>(BLEED),
                List.of("Sinking"), List.of(IDENTITY)))).isEqualTo(new Driver.ByCatalog());
    }

    @Test
    void driver_WhenEntitiesAndKeywords_DrivesFromTheFirstEntity() {
        assertThat(Driver.of(filters(Shelf.ALL_PUBLISHED, new TextFilter.Any(), new Option.None<>(),
                List.of("Sinking"), List.of(GIFT, IDENTITY)))).isEqualTo(new Driver.ByEntity(GIFT));
    }

    @Test
    void driver_WhenOnlyKeywords_DrivesFromTheFirstKeyword() {
        assertThat(Driver.of(filters(Shelf.RECOMMENDED, new TextFilter.Text("5F"), new Option.None<>(),
                List.of("Combustion", "Sinking"), List.of()))).isEqualTo(new Driver.ByKeyword("Combustion"));
    }

    @Test
    void of_WhenBrowsing_ReadsTheCatalogNewestFirstWithPageBounds() {
        CatalogPageSql sql = CatalogPageSql.of(browse(), PageRequest.of(2, 20));

        assertThat(sql.idPage()).isEqualTo("SELECT BIN_TO_UUID(d.planner_id) FROM planner_catalog d WHERE 1 = 1"
                + " ORDER BY d.first_published_at DESC LIMIT :size OFFSET :offset");
        assertThat(sql.count()).isEqualTo("SELECT COUNT(*) FROM planner_catalog d WHERE 1 = 1");
        assertThat(sql.params()).containsOnly(entry("size", 20), entry("offset", 40L));
    }

    @Test
    void of_WhenRecommendedInACategoryWithASearch_TestsThemOnTheCatalogRow() {
        CatalogPageSql sql = CatalogPageSql.of(filters(Shelf.RECOMMENDED, new TextFilter.Text("5F"),
                new Option.Some<>(BLEED), List.of(), List.of()), PageRequest.of(0, 20));

        assertThat(sql.count()).isEqualTo("SELECT COUNT(*) FROM planner_catalog d WHERE 1 = 1"
                + " AND d.category = :category AND d.recommended = TRUE"
                + " AND MATCH (d.title) AGAINST (:title IN BOOLEAN MODE)");
        assertThat(sql.params()).containsOnly(entry("category", "5F"), entry("title", "+\"bleed\""),
                entry("size", 20), entry("offset", 0L));
    }

    @Test
    void of_WhenEntitiesKeywordAndCategory_DrivesFromTheFirstEntityAndProbesTheRest() {
        CatalogPageSql sql = CatalogPageSql.of(filters(Shelf.ALL_PUBLISHED, new TextFilter.Text("5F"),
                new Option.None<>(), List.of("Sinking"), List.of(IDENTITY, GIFT)), PageRequest.of(0, 20));

        assertThat(sql.idPage()).isEqualTo("SELECT BIN_TO_UUID(d.planner_id) FROM planner_entity_filter d"
                + " WHERE d.entity_type = :e0type AND d.entity_id = :e0id"
                + " AND EXISTS (SELECT /*+ NO_SEMIJOIN() */ 1 FROM planner_catalog c"
                + " WHERE c.planner_id = d.planner_id AND c.category = :category)"
                + " AND EXISTS (SELECT /*+ NO_SEMIJOIN() */ 1 FROM planner_entity_filter e"
                + " WHERE e.entity_type = :e1type AND e.entity_id = :e1id"
                + " AND e.first_published_at = d.first_published_at AND e.planner_id = d.planner_id)"
                + " AND EXISTS (SELECT /*+ NO_SEMIJOIN() */ 1 FROM planner_keyword_filter k"
                + " WHERE k.keyword = :k0"
                + " AND k.first_published_at = d.first_published_at AND k.planner_id = d.planner_id)"
                + " ORDER BY d.first_published_at DESC, d.planner_id DESC LIMIT :size OFFSET :offset");
        assertThat(sql.params()).containsOnly(entry("e0type", "IDENTITY"), entry("e0id", 10101),
                entry("category", "5F"), entry("e1type", "EGO_GIFT"), entry("e1id", 9001), entry("k0", "Sinking"),
                entry("size", 20), entry("offset", 0L));
    }

    @Test
    void of_WhenOnlyKeywordsOnTheRecommendedShelf_DrivesFromTheFirstKeyword() {
        CatalogPageSql sql = CatalogPageSql.of(filters(Shelf.RECOMMENDED, new TextFilter.Any(), new Option.None<>(),
                List.of("Sinking", "Combustion"), List.of()), PageRequest.of(0, 20));

        assertThat(sql.count()).isEqualTo("SELECT COUNT(*) FROM planner_keyword_filter d WHERE d.keyword = :k0"
                + " AND EXISTS (SELECT /*+ NO_SEMIJOIN() */ 1 FROM planner_catalog c"
                + " WHERE c.planner_id = d.planner_id AND c.recommended = TRUE)"
                + " AND EXISTS (SELECT /*+ NO_SEMIJOIN() */ 1 FROM planner_keyword_filter k"
                + " WHERE k.keyword = :k1"
                + " AND k.first_published_at = d.first_published_at AND k.planner_id = d.planner_id)");
        assertThat(sql.params()).containsOnly(entry("k0", "Sinking"), entry("k1", "Combustion"),
                entry("size", 20), entry("offset", 0L));
    }

    @Test
    void of_WhenRequestValuesCarrySql_KeepsThemOutOfTheStatement() {
        String hostile = "x' OR 1=1 -- ";
        CatalogPageSql sql = CatalogPageSql.of(filters(Shelf.ALL_PUBLISHED, new TextFilter.Text(hostile),
                new Option.Some<>(new TitleSearch.Searchable(hostile)), List.of(hostile),
                List.of(IDENTITY)), PageRequest.of(0, 20));

        assertThat(sql.idPage()).doesNotContain(hostile).doesNotContain("10101");
        assertThat(sql.count()).doesNotContain(hostile).doesNotContain("10101");
        assertThat(sql.params().values()).allMatch(value -> value instanceof String
                || value instanceof Integer || value instanceof Long);
        assertThat(sql.params()).containsEntry("title", hostile).containsEntry("category", hostile)
                .containsEntry("k0", hostile);
    }

    @Test
    void params_WhenRead_AreAnImmutableCopy() {
        assertThat(CatalogPageSql.of(browse(), PageRequest.of(0, 20)).params())
                .isUnmodifiable()
                .isEqualTo(Map.of("size", 20, "offset", 0L));
    }
}
