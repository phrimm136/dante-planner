package org.danteplanner.backend.integration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.exception.PlannerLimitExceededException;
import org.danteplanner.backend.planner.service.PlannerCommandService;
import org.danteplanner.backend.planner.sync.SyncVersionValidator.WriteMode;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.UpsertRequests;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class PlannerCapRaceIT extends SharedMySqlContainerSupport {

    private static final int CREATES = 4;
    private static final UUID DEVICE = UUID.fromString("0b5d1f2e-0000-4000-8000-00000000ca95");

    @Autowired private UserRepository userRepository;
    @Autowired private PlannerSeeds plannerSeeds;
    @Autowired private PlannerCommandService commandService;
    @Autowired private DataSource dataSource;
    @Autowired private JdbcTemplate jdbc;

    @Value("${planner.max-per-user}")
    private int maxPlannersPerUser;

    private User owner;

    @BeforeEach
    void setUp() {
        owner = TestDataFactory.createTestUser(userRepository, "cap-race-owner@example.com");
        for (int planner = 0; planner < maxPlannersPerUser - 1; planner++) {
            TestDataFactory.createTestPlanner(plannerSeeds, owner, false);
        }
    }

    @Test
    void upsertPlanner_WhenFourFirstSavesRaceOneBelowTheCap_CreatesOneAndRefusesTheRest() throws Exception {
        List<CompletableFuture<Void>> creates = new ArrayList<>();
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement("SELECT id FROM users WHERE id = ? FOR UPDATE")) {
                lock.setLong(1, owner.getId());
                lock.executeQuery().close();
            }
            for (int create = 0; create < CREATES; create++) {
                UUID id = UUID.randomUUID();
                creates.add(LockWaits.waiting(LockWaits.holding(holder), () -> {
                    commandService.upsertPlanner(owner.getId(), DEVICE, id,
                            UpsertRequests.draft().id(id.toString()).build(), WriteMode.CHECKED);
                    return null;
                }, "a create queueing on the owner's row"));
            }
            holder.commit();
        }

        List<Throwable> refusals = new ArrayList<>();
        int created = 0;
        for (CompletableFuture<Void> create : creates) {
            try {
                Hang.get(create, "a create after the holder commits");
                created++;
            } catch (ExecutionException e) {
                refusals.add(e.getCause());
            }
        }

        assertThat(created).as("creates that committed").isOne();
        assertThat(refusals).hasSize(CREATES - 1).allMatch(PlannerLimitExceededException.class::isInstance);
        assertThat(activePlanners()).isEqualTo(maxPlannersPerUser);
    }

    private int activePlanners() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM planner p JOIN planner_content c ON c.planner_id = p.id"
                + " WHERE p.user_id = ? AND c.deleted_at IS NULL", Integer.class, owner.getId());
    }
}
