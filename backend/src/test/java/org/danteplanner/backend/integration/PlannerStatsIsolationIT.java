package org.danteplanner.backend.integration;

import javax.sql.DataSource;

import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.StoredComments;
import org.danteplanner.backend.comment.dto.CreateCommentRequest;
import org.danteplanner.backend.comment.service.CommentCommandService;
import org.danteplanner.backend.moderation.service.CommentModerationService;
import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.service.PlannerCatalogService;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Counter isolation: planner_stats is the single home of view/upvote/comment
 * counters — maintained on every transition and the source every read serves.
 */
class PlannerStatsIsolationIT extends ExclusiveDatabaseSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerStatsRepository statsRepository;

    @Autowired
    private PlannerCommentRepository commentRepository;

    @Autowired
    private CommentCommandService commentCommandService;

    @Autowired
    private CommentModerationService commentModerationService;

    @Autowired
    private PlannerCatalogService catalogService;


    private User owner;
    private User commenter;
    private User admin;
    private StoredPlanner planner;

    @BeforeEach
    void setUp() {
        cleanUp();
        owner = TestDataFactory.createTestUser(userRepository, "stats-owner@example.com");
        commenter = TestDataFactory.createTestUser(userRepository, "stats-commenter@example.com");
        admin = TestDataFactory.createAdmin(userRepository, "stats-admin@example.com");
        planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
        TestDataFactory.addToCatalog(plannerSeeds, catalogService, planner);
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    private void cleanUp() {
    }

    private void seedStats(int viewCount, int upvotes, int commentCount) {
        plannerSeeds.execute("DELETE FROM planner_stats WHERE planner_id = UUID_TO_BIN(?1)", planner.id().toString());
        plannerSeeds.persist(PlannerStats.builder()
                .plannerId(planner.id())
                .viewCount(viewCount)
                .upvotes(upvotes)
                .commentCount(commentCount)
                .build());
    }

    private int commentCount() {
        return statsRepository.findById(planner.id())
                .map(PlannerStats::getCommentCount)
                .orElse(-1);
    }

    // comment-count-maintained
    @Test
    void commentCountMaintained_WhenCreateAndDeleteTransitions_CounterTracks() {
        seedStats(0, 0, 0);

        UUID topLevelId = commentCommandService.createComment(planner.id(), commenter.getId(), null,
                new CreateCommentRequest("first", null)).id();
        assertThat(commentCount()).as("top-level comment increments").isEqualTo(1);

        UUID replyId = commentCommandService.createReply(topLevelId, owner.getId(), null, "a reply").id();
        assertThat(commentCount()).as("reply increments").isEqualTo(2);

        commentCommandService.deleteComment(replyId, owner.getId());
        assertThat(commentCount()).as("author delete decrements").isEqualTo(1);

        commentCommandService.deleteComment(replyId, owner.getId());
        assertThat(commentCount()).as("repeated delete is idempotent (already deleted)").isEqualTo(1);

        commentModerationService.deleteCommentByPublicId(admin.getId(), topLevelId, "cleanup");
        assertThat(commentCount()).as("moderator delete decrements").isEqualTo(0);

        commentModerationService.deleteCommentByPublicId(admin.getId(), topLevelId, "cleanup again");
        assertThat(commentCount()).as("idempotent moderator delete does not decrement").isEqualTo(0);

        // Floor: a live comment row the counter never accounted for (drift) must
        // not push the counter below zero on delete
        PlannerComment drifted = StoredComments.save(transactionManager, commentRepository, new JdbcTemplate(dataSource), new PlannerComment(planner.id(), commenter.getId(), null, 0), "drifted");
        commentCommandService.deleteComment(drifted.getPublicId(), commenter.getId());
        assertThat(commentCount()).as("decrement floors at zero").isEqualTo(0);
    }

    // counter-reads-from-stats
    @Test
    void counterReadsFromStats_WhenStatsSeeded_ListAndDetailServeThem() throws Exception {
        // No comment rows exist: any non-zero commentCount can only come from planner_stats.
        // The list is asserted BEFORE the detail: the detail request buffers a view
        // whose scheduled flush would otherwise race the list's viewCount read.
        seedStats(42, 5, 7);

        mockMvc.perform(get("/api/planner/md/published"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].viewCount").value(42))
                .andExpect(jsonPath("$.content[0].upvotes").value(5))
                .andExpect(jsonPath("$.content[0].commentCount").value(7));

        mockMvc.perform(get("/api/planner/md/published/{id}", planner.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewCount").value(42))
                .andExpect(jsonPath("$.upvotes").value(5))
                .andExpect(jsonPath("$.commentCount").value(7));
    }
}
