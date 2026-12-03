package org.danteplanner.backend.integration;

import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.dto.ModerationActionResponse;
import org.danteplanner.backend.moderation.entity.ModerationAction;
import org.danteplanner.backend.moderation.repository.ModerationActionRepository;
import org.danteplanner.backend.moderation.service.PlannerModerationService;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class ModerationReasonColumnIT extends SharedMySqlContainerSupport {

    private static final int COLUMN_CANNOT_BE_NULL = 1048;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerModerationService plannerModerationService;

    @Autowired
    private ModerationActionRepository moderationActionRepository;

    @Test
    void reasonColumn_WhenMigrated_RefusesNullAndDefaultsToEmpty() {
        User actor = TestDataFactory.createModerator(userRepository, "reason-column-actor@example.com");
        String withoutReason = UUID.randomUUID().toString();

        assertThat(jdbcTemplate.queryForMap("""
                SELECT IS_NULLABLE, COLUMN_DEFAULT FROM information_schema.columns
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'moderation_actions' AND COLUMN_NAME = 'reason'
                """)).isEqualTo(Map.of("IS_NULLABLE", "NO", "COLUMN_DEFAULT", ""));

        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO moderation_actions (action_type, actor_id, target_uuid, target_type, reason, created_at)
                VALUES ('UNPUBLISH_PLANNER', ?, ?, 'PLANNER', NULL, NOW(6))
                """, actor.getId(), UUID.randomUUID().toString()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(refused -> assertThat(((SQLException) NestedExceptionUtils.getMostSpecificCause(refused))
                        .getErrorCode()).isEqualTo(COLUMN_CANNOT_BE_NULL));

        jdbcTemplate.update("""
                INSERT INTO moderation_actions (action_type, actor_id, target_uuid, target_type, created_at)
                VALUES ('UNPUBLISH_PLANNER', ?, ?, 'PLANNER', NOW(6))
                """, actor.getId(), withoutReason);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT reason FROM moderation_actions WHERE target_uuid = ?", String.class, withoutReason))
                .isEmpty();
    }

    @Test
    void actionResponse_WhenTheActionCarriesNoReason_AnswersTheEmptyString() {
        User moderator = TestDataFactory.createModerator(userRepository, "reason-column-moderator@example.com");
        User owner = TestDataFactory.createTestUser(userRepository, "reason-column-owner@example.com");
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);

        plannerModerationService.unpublishPlanner(moderator.getId(), planner.id());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT reason FROM moderation_actions WHERE target_uuid = ? AND action_type = 'UNPUBLISH_PLANNER'",
                String.class, planner.id().toString()))
                .isEmpty();
        ModerationAction action = moderationActionRepository.findFirstByTargetUuidAndActionTypeOrderByCreatedAtDesc(
                planner.id().toString(), ModerationActionType.UNPUBLISH_PLANNER).orElseThrow();
        assertThat(ModerationActionResponse.fromEntity(action, "", "").reason()).isEmpty();
    }
}
