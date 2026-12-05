package org.danteplanner.backend.moderation;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.moderation.dto.HidePlannerRequest;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.integration.SharedMySqlContainerSupport;
import org.danteplanner.backend.moderation.service.PlannerModerationService;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.service.PlannerCommandService;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.Rejections.assertRejected;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class PlannerModerationServiceIT extends SharedMySqlContainerSupport {

    @Autowired
    private PlannerModerationService moderationService;

    @Autowired
    private PlannerCommandService plannerCommandService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerRepository plannerRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private JdbcTemplate jdbc;

    private User owner;
    private User moderator;
    private User admin;

    @BeforeEach
    void setUp() {
        owner = TestDataFactory.createTestUser(userRepository, "moderated-owner@example.com");
        moderator = TestDataFactory.createModerator(userRepository, "unpublishing-mod@example.com");
        admin = TestDataFactory.createAdmin(userRepository, "unpublishing-admin@example.com");
    }

    private StoredPlanner persisted(UUID plannerId) {
        return plannerRepository.findAggregate(plannerId).orElseThrow();
    }

    @Test
    void unpublishPlanner_WhenModeratorUnpublishes_Succeeds() {
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);

        moderationService.unpublishPlanner(moderator.getId(), planner.id());

        StoredPlanner persisted = persisted(planner.id());
        assertThat(persisted.id()).isEqualTo(planner.id());
        assertThat(persisted.publication().isPublished()).isFalse();
    }

    @Test
    void unpublishPlanner_WhenAdminUnpublishes_Succeeds() {
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);

        moderationService.unpublishPlanner(admin.getId(), planner.id());

        assertThat(persisted(planner.id()).publication().isPublished()).isFalse();
    }

    @Test
    void unpublishPlanner_WhenAlreadyUnpublished_Succeeds() {
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, false);

        moderationService.unpublishPlanner(moderator.getId(), planner.id());

        assertThat(persisted(planner.id()).publication().isPublished()).isFalse();
    }

    @Test
    void unpublishPlanner_WhenNonExistentPlanner_ThrowsPlannerNotFoundException() {
        UUID nonExistentId = UUID.randomUUID();

        assertRejected(() -> moderationService.unpublishPlanner(moderator.getId(), nonExistentId))
                .withCode("PLANNER_NOT_FOUND");
    }

    @Test
    void unpublishPlanner_WhenDeletedPlanner_ThrowsPlannerNotFoundException() {
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
        plannerCommandService.deletePlanner(owner.getId(), planner.id());

        assertRejected(() -> moderationService.unpublishPlanner(moderator.getId(), planner.id()))
                .withCode("PLANNER_NOT_FOUND");
    }

    @Test
    void hideFromRecommended_WhenTheModeratorIsDemotedBeforeTheHideReadsTheActor_IsRefusedAndHidesNothing()
            throws Exception {
        User demoted = TestDataFactory.createModerator(userRepository, "demoted-first-mod@example.com");
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
        CompletableFuture<Void> hide;

        try (Connection holder = jdbc.getDataSource().getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement demote = holder.prepareStatement("UPDATE users SET role = 'NORMAL' WHERE id = ?")) {
                demote.setLong(1, demoted.getId());
                demote.executeUpdate();
            }
            hide = LockWaits.waiting(LockWaits.holding(holder), () -> {
                moderationService.hideFromRecommended(planner.id(), demoted.getId(), new HidePlannerRequest("demoted"));
                return null;
            }, "the hide queueing on the demotion");
            holder.commit();
        }

        assertThat(failureOf(hide)).as("the hide of a moderator demoted before it").isNotNull();
        assertThat(hidden(planner.id())).isFalse();
    }

    @Test
    void hideFromRecommended_WhenADemotionCommitsBeforeItsWrite_TheDemotionWaitsOrTheHideIsRefused()
            throws Exception {
        User demoted = TestDataFactory.createModerator(userRepository, "demoted-later-mod@example.com");
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
        CompletableFuture<Void> hide;
        CompletableFuture<Void> demotion;
        boolean demotedWhileTheHideWaited;

        try (Connection holder = jdbc.getDataSource().getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT planner_id FROM planner_moderation WHERE planner_id = UUID_TO_BIN(?) FOR UPDATE")) {
                lock.setString(1, planner.id().toString());
                lock.executeQuery().close();
            }
            hide = LockWaits.waiting(LockWaits.holding(holder), () -> {
                moderationService.hideFromRecommended(planner.id(), demoted.getId(), new HidePlannerRequest("demoted"));
                return null;
            }, "the hide queueing before its write");
            demotion = LockWaits.waiting(LockWaits.holding(holder), () -> {
                jdbc.update(LockWaits.tagged("UPDATE users SET role = 'NORMAL' WHERE id = ?"), demoted.getId());
                return null;
            }, "the demotion waiting on the hide or committing");
            demotedWhileTheHideWaited = demotion.isDone() && !hide.isDone();
            holder.commit();
        }

        Throwable hideFailure = failureOf(hide);
        assertThat(failureOf(demotion)).isNull();
        List<String> defects = new ArrayList<>();
        if (hideFailure == null && demotedWhileTheHideWaited) {
            defects.add("the hide committed after a demotion that committed while it waited");
        }
        if (hideFailure != null && hidden(planner.id())) {
            defects.add("a refused hide left the planner hidden");
        }
        assertThat(defects).isEmpty();
    }

    private boolean hidden(UUID plannerId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT hidden_from_recommended FROM planner_moderation WHERE planner_id = UUID_TO_BIN(?)",
                Boolean.class, plannerId.toString()));
    }

    private static Throwable failureOf(CompletableFuture<Void> racer) {
        try {
            Hang.get(racer, "a racer after the holder commits");
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }
}
