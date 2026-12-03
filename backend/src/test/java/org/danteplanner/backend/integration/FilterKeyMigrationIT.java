package org.danteplanner.backend.integration;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("containerized")
class FilterKeyMigrationIT {

    private static final String MIGRATION = "filter keys carry publication time";
    private static final LocalDateTime T1 = LocalDateTime.parse("2026-01-10T03:04:05.123456");
    private static final LocalDateTime T2 = LocalDateTime.parse("2026-02-20T06:07:08.654321");

    @Test
    void migration_WhenFilterRowsExistBeforeIt_BackfillsEachFromItsPublication() {
        try (MigrationReplay replay = MigrationReplay.before(MIGRATION)) {
            JdbcTemplate jdbc = replay.jdbc();
            owner(jdbc);
            UUID first = publishedPlanner(jdbc, T1);
            UUID second = publishedPlanner(jdbc, T2);

            replay.migrateOne();

            assertThat(filterTimes(jdbc, "planner_entity_filter", first)).containsExactly(T1);
            assertThat(filterTimes(jdbc, "planner_entity_filter", second)).containsExactly(T2);
            assertThat(filterTimes(jdbc, "planner_keyword_filter", first)).containsExactly(T1);
            assertThat(filterTimes(jdbc, "planner_keyword_filter", second)).containsExactly(T2);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM planner_entity_filter", Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM planner_keyword_filter", Integer.class)).isEqualTo(2);
        }
    }

    @Test
    void migration_WhenItHasRun_TheOneArgumentProcedureIsGone() {
        try (MigrationReplay replay = MigrationReplay.before(MIGRATION)) {
            JdbcTemplate jdbc = replay.jdbc();
            assertThat(jdbc.queryForMap("SHOW CREATE PROCEDURE rebuild_planner_filters")).isNotEmpty();

            replay.migrateOne();

            assertThatThrownBy(() -> jdbc.queryForMap("SHOW CREATE PROCEDURE rebuild_planner_filters"))
                    .rootCause()
                    .hasMessageContaining("does not exist");
            assertThat(jdbc.queryForMap("SHOW CREATE PROCEDURE rebuild_planner_filters_scoped")).isNotEmpty();
        }
    }

    @Test
    void migration_WhenItHasRun_BothPrimaryKeysCarryThePublicationTime() {
        try (MigrationReplay replay = MigrationReplay.before(MIGRATION)) {
            JdbcTemplate jdbc = replay.jdbc();
            assertThat(primaryKey(jdbc, "planner_entity_filter")).containsExactly("entity_type", "entity_id", "planner_id");
            assertThat(primaryKey(jdbc, "planner_keyword_filter")).containsExactly("keyword", "planner_id");

            replay.migrateOne();

            assertThat(primaryKey(jdbc, "planner_entity_filter"))
                    .containsExactly("entity_type", "entity_id", "first_published_at", "planner_id");
            assertThat(primaryKey(jdbc, "planner_keyword_filter"))
                    .containsExactly("keyword", "first_published_at", "planner_id");
        }
    }

    @Test
    void migration_WhenAFilterRowsPlannerWasNeverPublished_RemovesTheRowAndCompletes() {
        try (MigrationReplay replay = MigrationReplay.before(MIGRATION)) {
            JdbcTemplate jdbc = replay.jdbc();
            owner(jdbc);
            UUID published = publishedPlanner(jdbc, T1);
            UUID draft = plannerCore(jdbc);
            jdbc.update("INSERT INTO planner_publication (planner_id, published, first_published_at, "
                    + "owner_notifications_enabled) VALUES (UUID_TO_BIN(?), FALSE, NULL, TRUE)", draft.toString());
            filterRows(jdbc, draft);
            UUID withoutPublication = UUID.randomUUID();
            jdbc.update("INSERT INTO planner (id, user_id, planner_type, created_at) "
                    + "VALUES (UUID_TO_BIN(?), 1, 'MIRROR_DUNGEON', NOW(6))", withoutPublication.toString());
            jdbc.update("INSERT INTO planner_entity_filter (entity_type, entity_id, planner_id) "
                    + "VALUES ('IDENTITY', 10101, UUID_TO_BIN(?))", withoutPublication.toString());

            replay.migrateOne();

            assertThat(filterTimes(jdbc, "planner_entity_filter", published)).containsExactly(T1);
            assertThat(filterTimes(jdbc, "planner_keyword_filter", published)).containsExactly(T1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM planner_entity_filter", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM planner_keyword_filter", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM planner_entity_filter "
                    + "WHERE first_published_at IS NULL) + (SELECT COUNT(*) FROM planner_keyword_filter "
                    + "WHERE first_published_at IS NULL)", Integer.class)).isZero();
            assertThat(primaryKey(jdbc, "planner_entity_filter"))
                    .containsExactly("entity_type", "entity_id", "first_published_at", "planner_id");
            assertThat(primaryKey(jdbc, "planner_keyword_filter"))
                    .containsExactly("keyword", "first_published_at", "planner_id");
        }
    }

    private static void owner(JdbcTemplate jdbc) {
        jdbc.update("INSERT INTO users (id, public_id, email, provider, provider_id, username_epithet, "
                + "username_suffix, role, created_at, updated_at) VALUES (1, UNHEX('11111111111111111111111111111111'), "
                + "'replay-user@test.local', 'google', 'replay_google_001', 'RATIONAL', 'A1B2C', 'NORMAL', NOW(), NOW())");
    }

    private static UUID publishedPlanner(JdbcTemplate jdbc, LocalDateTime firstPublishedAt) {
        UUID id = plannerCore(jdbc);
        jdbc.update("INSERT INTO planner_publication (planner_id, published, first_published_at, "
                + "owner_notifications_enabled) VALUES (UUID_TO_BIN(?), TRUE, ?, TRUE)", id.toString(), firstPublishedAt);
        filterRows(jdbc, id);
        return id;
    }

    private static UUID plannerCore(JdbcTemplate jdbc) {
        UUID id = UUID.randomUUID();
        String bin = id.toString();
        jdbc.update("INSERT INTO planner (id, user_id, planner_type, created_at) "
                + "VALUES (UUID_TO_BIN(?), 1, 'MIRROR_DUNGEON', NOW(6))", bin);
        jdbc.update("INSERT INTO planner_content (planner_id, title, status, category, selected_keywords, content, "
                + "content_schema_version, game_content_version, sync_version, row_lock_version, last_modified_at) "
                + "VALUES (UUID_TO_BIN(?), 'Replay Planner', 'saved', '5F', '[\"Sinking\"]', "
                + "JSON_OBJECT('selectedKeywords', JSON_ARRAY('Sinking'), 'equipment', JSON_OBJECT(), "
                + "'selectedGiftIds', JSON_ARRAY(), 'observationGiftIds', JSON_ARRAY(), "
                + "'comprehensiveGiftIds', JSON_ARRAY(), 'floorSelections', JSON_ARRAY()), 1, 6, 1, 0, NOW(6))", bin);
        jdbc.update("INSERT INTO planner_moderation (planner_id, taken_down_at, hidden_from_recommended) "
                + "VALUES (UUID_TO_BIN(?), NULL, FALSE)", bin);
        return id;
    }

    private static void filterRows(JdbcTemplate jdbc, UUID id) {
        String bin = id.toString();
        jdbc.update("INSERT INTO planner_entity_filter (entity_type, entity_id, planner_id) "
                + "VALUES ('IDENTITY', 10101, UUID_TO_BIN(?))", bin);
        jdbc.update("INSERT INTO planner_keyword_filter (keyword, planner_id) VALUES ('Sinking', UUID_TO_BIN(?))", bin);
    }

    private static List<LocalDateTime> filterTimes(JdbcTemplate jdbc, String table, UUID plannerId) {
        return jdbc.query("SELECT first_published_at FROM " + table + " WHERE planner_id = UUID_TO_BIN(?)",
                (row, number) -> row.getObject(1, LocalDateTime.class), plannerId.toString());
    }

    private static List<String> primaryKey(JdbcTemplate jdbc, String table) {
        return jdbc.queryForList("SELECT column_name FROM information_schema.statistics "
                + "WHERE table_schema = DATABASE() AND table_name = ? AND index_name = 'PRIMARY' "
                + "ORDER BY seq_in_index", String.class, table);
    }
}
