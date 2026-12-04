package org.danteplanner.backend.integration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.danteplanner.backend.planner.service.PlannerKeywordBackfillService;
import org.danteplanner.backend.planner.service.PlannerKeywordBackfillService.BackfillCursor;
import org.danteplanner.backend.planner.service.PlannerKeywordBackfillService.BackfillPage;
import org.danteplanner.backend.shared.lock.LockOrder;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PlannerKeywordBackfillLockOrderIT extends ExclusiveDatabaseSupport {

    private static final List<UUID> IDS_IN_KEY_ORDER = List.of(
            UUID.fromString("00000000-0000-4000-8000-000000000001"),
            UUID.fromString("7fffffff-ffff-4fff-bfff-fffffffffff1"),
            UUID.fromString("80000000-0000-4000-8000-000000000001"),
            UUID.fromString("ffffffff-ffff-4fff-bfff-fffffffffff1"));

    @Autowired
    private PlannerKeywordBackfillService backfillService;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        emptyPlannerTables(jdbc);
        User owner = TestDataFactory.createTestUser(userRepository, "backfill-lock-order@example.com");
        for (UUID id : IDS_IN_KEY_ORDER.reversed()) {
            TestDataFactory.planner(owner).id(id).published(false).save(plannerSeeds);
            jdbc.update("UPDATE planner_content SET selected_keywords = JSON_ARRAY('NotAKeyword')"
                    + " WHERE planner_id = UUID_TO_BIN(?)", id.toString());
        }
    }

    @Test
    void storedKeyOrder_WhenMysqlSortsThePlannerKey_MatchesTheLockOrderComparison() {
        List<UUID> mysqlOrder = jdbc.queryForList(
                "SELECT BIN_TO_UUID(planner_id) FROM planner_content ORDER BY planner_id", String.class)
                .stream().map(UUID::fromString).toList();

        assertThat(mysqlOrder).containsExactlyElementsOf(IDS_IN_KEY_ORDER)
                .isSortedAccordingTo(LockOrder::compareStoredKeys);
    }

    @Test
    void backfillPage_WhenItsStalePlannersLieOnBothSidesOfTheSignBit_LocksAndCorrectsEveryOneWithoutARefusal() {
        BackfillPage page = backfillService.backfillPage(new BackfillCursor.Start(), IDS_IN_KEY_ORDER.size());

        assertThat(page.scanned()).isEqualTo(IDS_IN_KEY_ORDER.size());
        assertThat(page.corrected()).isEqualTo(IDS_IN_KEY_ORDER.size());
        assertThat(page.next()).isEqualTo(new BackfillCursor.After(IDS_IN_KEY_ORDER.getLast()));
    }
}
