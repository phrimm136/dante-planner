package org.danteplanner.backend.integration;

import org.danteplanner.backend.planner.dto.CatalogQuery.Shelf;
import org.danteplanner.backend.planner.dto.CatalogQuery.TextFilter;
import org.danteplanner.backend.planner.dto.TitleSearch;
import org.danteplanner.backend.planner.repository.CatalogFilters;
import org.danteplanner.backend.planner.repository.CatalogFilters.EntityRef;
import org.danteplanner.backend.planner.repository.CatalogPageSql;
import org.danteplanner.backend.shared.entity.ContentEntityType;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogAccessPathIT extends ExclusiveDatabaseSupport {

    private static final int PLANNERS = 2000;
    private static final int IDENTITIES_PER_PLANNER = 12;
    private static final int IDENTITY_POOL = 150;
    private static final int FIRST_IDENTITY = 10101;
    private static final LocalDateTime FIRST_PUBLICATION = LocalDateTime.of(2026, 1, 1, 0, 0);

    private static final Set<String> POINT_LOOKUPS = Set.of("eq_ref", "ref", "const");

    private static final EntityRef IDENTITY = new EntityRef(ContentEntityType.IDENTITY, 10101);
    private static final EntityRef SECOND_IDENTITY = new EntityRef(ContentEntityType.IDENTITY, 10102);

    private static Long owner;

    @Autowired
    private DataSource dataSource;

    @BeforeAll
    static void seed(@Autowired DataSource dataSource, @Autowired UserRepository userRepository) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        emptyPlannerTables(jdbc);
        owner = TestDataFactory.createTestUser(userRepository, "access-path@example.com").getId();
        List<Object[]> planners = new ArrayList<>();
        List<Object[]> publications = new ArrayList<>();
        List<Object[]> catalog = new ArrayList<>();
        List<Object[]> entities = new ArrayList<>();
        List<Object[]> keywords = new ArrayList<>();
        for (int n = 0; n < PLANNERS; n++) {
            String id = UUID.randomUUID().toString();
            LocalDateTime publishedAt = FIRST_PUBLICATION.plusMinutes(n);
            planners.add(new Object[] {id, owner, publishedAt});
            publications.add(new Object[] {id, publishedAt});
            catalog.add(new Object[] {id, category(n), "Access Path " + n, publishedAt, n % 100 == 0});
            for (int j = 0; j < IDENTITIES_PER_PLANNER; j++) {
                entities.add(new Object[] {FIRST_IDENTITY + (n * 7 + j * 13) % IDENTITY_POOL, publishedAt, id});
            }
            if (n % 3 == 0) {
                keywords.add(new Object[] {"Sinking", publishedAt, id});
            }
            if (n % 5 == 0) {
                keywords.add(new Object[] {"Combustion", publishedAt, id});
            }
        }
        jdbc.batchUpdate("INSERT INTO planner (id, user_id, planner_type, created_at) "
                + "VALUES (UUID_TO_BIN(?), ?, 'MIRROR_DUNGEON', ?)", planners);
        jdbc.batchUpdate("INSERT INTO planner_publication (planner_id, published, first_published_at, "
                + "owner_notifications_enabled) VALUES (UUID_TO_BIN(?), TRUE, ?, TRUE)", publications);
        jdbc.batchUpdate("INSERT INTO planner_catalog (planner_id, planner_type, category, title, first_published_at, "
                + "recommended) VALUES (UUID_TO_BIN(?), 'MIRROR_DUNGEON', ?, ?, ?, ?)", catalog);
        jdbc.batchUpdate("INSERT INTO planner_entity_filter (entity_type, entity_id, first_published_at, planner_id) "
                + "VALUES ('IDENTITY', ?, ?, UUID_TO_BIN(?))", entities);
        jdbc.batchUpdate("INSERT INTO planner_keyword_filter (keyword, first_published_at, planner_id) "
                + "VALUES (?, ?, UUID_TO_BIN(?))", keywords);
        jdbc.queryForList("ANALYZE TABLE planner_catalog, planner_entity_filter, planner_keyword_filter");
        System.out.println("access path baseline: " + jdbc.queryForList(
                "EXPLAIN SELECT * FROM planner_catalog ORDER BY first_published_at DESC LIMIT 20"));
    }

    @AfterAll
    static void removeSeed(@Autowired DataSource dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of("planner_entity_filter", "planner_keyword_filter", "planner_catalog",
                "planner_publication")) {
            jdbc.update("DELETE FROM " + table + " WHERE planner_id IN (SELECT id FROM planner WHERE user_id = ?)",
                    owner);
        }
        jdbc.update("DELETE FROM planner WHERE user_id = ?", owner);
    }

    private static String category(int n) {
        if (n % 20 == 0) {
            return "5F";
        }
        return n % 141 == 0 ? "10F" : "15F";
    }

    static Stream<Arguments> listShapes() {
        return Stream.of(
                Arguments.of("none",
                        filters(Shelf.ALL_PUBLISHED, anyCategory(), List.of(), List.of()),
                        "idx_catalog_recent"),
                Arguments.of("category 5F",
                        filters(Shelf.ALL_PUBLISHED, inCategory("5F"), List.of(), List.of()),
                        "idx_catalog_recent"),
                Arguments.of("shelf RECOMMENDED",
                        filters(Shelf.RECOMMENDED, anyCategory(), List.of(), List.of()),
                        "idx_catalog_recommended"),
                Arguments.of("shelf RECOMMENDED, category 15F",
                        filters(Shelf.RECOMMENDED, inCategory("15F"), List.of(), List.of()),
                        "idx_catalog_recommended"),
                Arguments.of("identity 10101",
                        filters(Shelf.ALL_PUBLISHED, anyCategory(), List.of(), List.of(IDENTITY)),
                        "PRIMARY"),
                Arguments.of("identity 10101, identity 10102",
                        filters(Shelf.ALL_PUBLISHED, anyCategory(), List.of(), List.of(IDENTITY, SECOND_IDENTITY)),
                        "PRIMARY"),
                Arguments.of("identity 10101, keyword Sinking",
                        filters(Shelf.ALL_PUBLISHED, anyCategory(), List.of("Sinking"), List.of(IDENTITY)),
                        "PRIMARY"),
                Arguments.of("identity 10101, category 5F",
                        filters(Shelf.ALL_PUBLISHED, inCategory("5F"), List.of(), List.of(IDENTITY)),
                        "PRIMARY"),
                Arguments.of("identity 10101, shelf RECOMMENDED",
                        filters(Shelf.RECOMMENDED, anyCategory(), List.of(), List.of(IDENTITY)),
                        "PRIMARY"),
                Arguments.of("keyword Sinking",
                        filters(Shelf.ALL_PUBLISHED, anyCategory(), List.of("Sinking"), List.of()),
                        "PRIMARY"),
                Arguments.of("keyword Sinking, keyword Combustion",
                        filters(Shelf.ALL_PUBLISHED, anyCategory(), List.of("Sinking", "Combustion"), List.of()),
                        "PRIMARY"),
                Arguments.of("keyword Sinking, category 5F",
                        filters(Shelf.ALL_PUBLISHED, inCategory("5F"), List.of("Sinking"), List.of()),
                        "PRIMARY"));
    }

    private static CatalogFilters filters(Shelf shelf, TextFilter category, List<String> keywords,
            List<EntityRef> entities) {
        return new CatalogFilters(shelf, category, new Option.None<>(), keywords, entities);
    }

    private static TextFilter anyCategory() {
        return new TextFilter.Any();
    }

    private static TextFilter inCategory(String category) {
        return new TextFilter.Text(category);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("listShapes")
    void idPage_WhenTheListHasNoTitleSearch_ReadsNewestFirstWithoutSorting(String shape, CatalogFilters filters,
            String key) {
        List<Map<String, Object>> plan = explain(filters);
        System.out.println("access path (" + shape + "): " + plan);

        assertThat(plan).as(shape).noneMatch(row -> String.valueOf(row.get("Extra")).contains("Using filesort")
                || String.valueOf(row.get("Extra")).contains("Using temporary"));
        assertThat(plan).as(shape).noneMatch(row -> "ALL".equals(row.get("type")));
        assertThat(plan.getFirst()).as(shape)
                .containsEntry("table", "d")
                .containsEntry("key", key);
        assertThat(plan.subList(1, plan.size())).as(shape)
                .allMatch(row -> POINT_LOOKUPS.contains(String.valueOf(row.get("type"))));
    }

    @Test
    void idPage_WhenTheListIsATitleSearch_DrivesFromTheTitleIndex() {
        TitleSearch.Searchable search = (TitleSearch.Searchable) TitleSearch.parse("Access Path");
        for (CatalogFilters filters : List.of(
                new CatalogFilters(Shelf.ALL_PUBLISHED, new TextFilter.Any(), new Option.Some<>(search), List.of(),
                        List.of()),
                new CatalogFilters(Shelf.ALL_PUBLISHED, new TextFilter.Any(), new Option.Some<>(search),
                        List.of("Sinking"), List.of(IDENTITY)))) {
            List<Map<String, Object>> plan = explain(filters);
            System.out.println("access path (title search, " + filters.entities().size() + " entity, "
                    + filters.keywords().size() + " keyword): " + plan);

            assertThat(plan.getFirst()).containsEntry("table", "d").containsEntry("key", "ftx_title");
        }
    }

    private List<Map<String, Object>> explain(CatalogFilters filters) {
        CatalogPageSql sql = CatalogPageSql.of(filters, PageRequest.of(0, 20));
        return new NamedParameterJdbcTemplate(dataSource).queryForList("EXPLAIN " + sql.idPage(), sql.params());
    }
}
