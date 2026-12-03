package org.danteplanner.backend.integration;

import java.util.List;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.config.TestConfig;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class SchemaInventoryIT extends SharedMySqlContainerSupport {

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void schema_WhenEveryMigrationHasRun_HoldsNoUnownedIndex() {
        List<String> removed = List.of(
                "idx_notification_public_id", "idx_notifications_user_read",
                "idx_notifications_user_deleted_read_created", "idx_notifications_created",
                "idx_notifications_planner", "idx_users_banned_at", "idx_users_username_keyword",
                "idx_users_username_suffix_deleted", "idx_users_deleted_at", "idx_moderation_target_type",
                "idx_moderation_type", "idx_comment_planner");

        List<String> present = jdbc.queryForList(
                "SELECT DISTINCT index_name FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() "
                        + "AND table_name IN ('notifications', 'users', 'moderation_actions', 'planner_comments')",
                String.class);

        assertThat(present).doesNotContainAnyElementsOf(removed);
    }

    @Test
    void schema_WhenEveryMigrationHasRun_HoldsTheThreeReplacementIndexes() {
        assertThat(columnsOf("notifications", "idx_notifications_read_at")).containsExactly("read_at");
        assertThat(columnsOf("planner_comments", "idx_comment_planner_created"))
                .containsExactly("planner_id", "created_at");
        assertThat(columnsOf("user_settings", "idx_user_settings_publication_fanout"))
                .containsExactly("notify_new_publications", "user_id");
    }

    @Test
    void schema_WhenEveryMigrationHasRun_HasNoViewOrBookmarkTable() {
        Integer tables = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name IN ('planner_views', 'planner_bookmarks')",
                Integer.class);

        assertThat(tables).isZero();
    }

    @Test
    void plannerCommentsForeignKey_WhenEveryMigrationHasRun_IsBackedByTheReplacement() {
        List<String> leading = jdbc.queryForList(
                "SELECT index_name FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() AND table_name = 'planner_comments' "
                        + "AND seq_in_index = 1 AND column_name = 'planner_id'",
                String.class);

        assertThat(leading).containsExactly("idx_comment_planner_created");
    }

    private List<String> columnsOf(String table, String index) {
        return jdbc.queryForList(
                "SELECT column_name FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ? "
                        + "ORDER BY seq_in_index",
                String.class, table, index);
    }
}
