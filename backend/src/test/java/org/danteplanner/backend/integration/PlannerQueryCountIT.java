package org.danteplanner.backend.integration;

import javax.sql.DataSource;

import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.StoredComments;
import org.danteplanner.backend.planner.dto.CatalogQuery;
import org.danteplanner.backend.planner.dto.CatalogQuery.Shelf;
import org.danteplanner.backend.planner.dto.CatalogQuery.TextFilter;
import org.danteplanner.backend.planner.dto.PublicPlannerResponse;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.comment.entity.PlannerComment;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.planner.entity.VoteType;
import org.danteplanner.backend.planner.entity.PlannerVote;
import org.danteplanner.backend.comment.dto.CreateCommentRequest;
import org.danteplanner.backend.comment.repository.PlannerCommentRepository;
import org.danteplanner.backend.comment.service.CommentCommandService;
import org.danteplanner.backend.comment.service.CommentQueryService;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.repository.PlannerVoteRepository;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.service.UserSettingsService;
import org.danteplanner.backend.planner.service.PlannerCatalogService;
import org.danteplanner.backend.planner.service.PublishedPlannerQueryService;
import org.danteplanner.backend.support.ThreadStatementCounter;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.shared.security.Viewer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * N+1 guard for the list read-paths.
 *
 * <p>Locks in the prepared-statement count of the three filter shapes the published and
 * recommended endpoints compose — plain browse, recommended browse, and title search — both as an
 * absolute budget for a one-row page and as a slope against the number of result rows. A
 * regression that drops an {@code @EntityGraph}/JOIN FETCH or a batch {@code findBy...In} would
 * make the count grow with row count, failing the slope assertion.</p>
 *
 * <p>The database is the exclusive one, emptied of catalog rows at each test's start: the measured
 * calls are list reads over every published planner, so a row another class published would add
 * to the page whose statement-count slope the assertion bounds.</p>
 *
 * <p>The class is deliberately NOT {@code @Transactional}: each measured service call runs in
 * its own fresh read-only transaction (a new Hibernate session), so the author and the
 * vote/comment context must actually be fetched from the database rather than served
 * from a shared L1 cache — otherwise an N+1 would be masked and the assertion would be a tautology.</p>
 */
class PlannerQueryCountIT extends ExclusiveDatabaseSupport {

    private static final int SMALL_SET = 3;
    private static final int LARGE_SET = 8;
    // Page size must exceed the larger set so Spring Data skips the count query symmetrically
    // for both measurements (PageableExecutionUtils optimization), keeping the comparison about
    // N+1 only.
    private static final Pageable PAGE = PageRequest.of(0, 20);

    // A one-row page keeps the absolute counts independent of how many rows the class has
    // accumulated: the row-proportional part of the count is pinned at one, and the page is
    // always full so Spring Data always issues the count query.
    private static final Pageable ONE_ROW_PAGE = PageRequest.of(0, 1);

    // Seeded titles all carry this token so the title-search shape returns this class's rows.
    private static final String SEARCH_MARKER = "querycountmarker";

    // Id page + count + catalog rows + core info + stats + votes
    private static final long PUBLISHED_LIST_STATEMENTS = 6;
    private static final long RECOMMENDED_LIST_STATEMENTS = 6;
    private static final long SEARCH_LIST_STATEMENTS = 6;
    private static final long THREAD_STATEMENTS = 4;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private PlannerVoteRepository plannerVoteRepository;

    @Autowired
    private PlannerCommentRepository plannerCommentRepository;

    @Autowired
    private CommentCommandService commentCommandService;

    @Autowired
    private CommentQueryService commentQueryService;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserSettingsService userSettingsService;

    @Autowired
    private PlannerStatsRepository plannerStatsRepository;

    @Autowired
    private PlannerCatalogRepository plannerCatalogRepository;

    @Autowired
    private PlannerCatalogService plannerCatalogService;

    @Autowired
    private PublishedPlannerQueryService publishedPlannerQueryService;

    @Value("${planner.recommended-threshold}")
    private int recommendedThreshold;

    private Long viewerId;

    @BeforeEach
    void setUp() {
        plannerSeeds.execute("DELETE FROM planner_catalog");

        // A distinct viewer drives the authenticated read-path (vote + comment batches).
        viewerId = TestDataFactory.createTestUser(userRepository, "viewer@example.com").getId();
    }

    /** The filter set the {@code /published} endpoint composes for a plain browse. */
    private static CatalogQuery publishedBrowse() {
        return new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(), Map.of());
    }

    /** The filter set the {@code /recommended} endpoint composes for a plain browse. */
    private static CatalogQuery recommendedBrowse() {
        return new CatalogQuery(Shelf.RECOMMENDED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(), Map.of());
    }

    /** The filter set either endpoint composes for a title search. */
    private static CatalogQuery titleSearch() {
        return new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(SEARCH_MARKER), List.of(), Map.of());
    }

    @Test
    void publishedListing_WhenResultSizeVaries_StatementCountConstant() {
        assertConstantStatementCount(() -> measure(publishedBrowse(), PAGE));
    }

    @Test
    void recommendedListing_WhenResultSizeVaries_StatementCountConstant() {
        assertConstantStatementCount(() -> measure(recommendedBrowse(), PAGE), true);
    }

    @Test
    void searchListing_WhenResultSizeVaries_StatementCountConstant() {
        assertConstantStatementCount(() -> measure(titleSearch(), PAGE));
    }

    @Test
    void publishedListing_WhenOneRowPage_IssuesFixedStatementCount() {
        seedPlanners(SMALL_SET, false);
        assertFixedStatementCount(PlannerQueryCountIT::publishedBrowse, PUBLISHED_LIST_STATEMENTS);
    }

    @Test
    void recommendedListing_WhenOneRowPage_IssuesFixedStatementCount() {
        seedPlanners(SMALL_SET, true);
        assertFixedStatementCount(PlannerQueryCountIT::recommendedBrowse, RECOMMENDED_LIST_STATEMENTS);
    }

    @Test
    void searchListing_WhenOneRowPage_IssuesFixedStatementCount() {
        seedPlanners(SMALL_SET, false);
        assertFixedStatementCount(PlannerQueryCountIT::titleSearch, SEARCH_LIST_STATEMENTS);
    }

    @Test
    void searchListing_WhenNoWordIsSearchable_IssuesNoStatement() {
        seedPlanners(SMALL_SET, false);

        for (Viewer viewer : List.of(new Viewer.Member(viewerId), new Viewer.Guest())) {
            for (String searchTerm : List.of("e", "x y")) {
                CatalogQuery unsearchable = new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null),
                        TextFilter.nonBlank(searchTerm), List.of(), Map.of());
                ThreadStatementCounter.start();
                Page<PublicPlannerResponse> page = publishedPlannerQueryService
                        .searchPlanners(unsearchable, PAGE, viewer).value();
                long statements = ThreadStatementCounter.stop();

                assertThat(page.getContent()).as("page for %s as %s", searchTerm, viewer).isEmpty();
                assertThat(page.getTotalElements()).as("total for %s as %s", searchTerm, viewer).isZero();
                assertThat(statements).as("statements for %s as %s", searchTerm, viewer).isZero();
            }
        }
    }

    @Test
    void userLoad_WhenFoundById_PreparesOneStatement() {
        userSettingsService.getOrCreateEntity(viewerId);

        ThreadStatementCounter.start();
        assertThat(userRepository.findById(viewerId)).isPresent();

        assertThat(ThreadStatementCounter.stop())
                .as("statements prepared by findById")
                .isEqualTo(1);
    }

    @Test
    void commentThread_WhenTheNumberOfCommentsVaries_IssuesFixedStatementCount() {
        User author = TestDataFactory.createTestUser(userRepository, "thread-author@example.com");
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, author, true);
        comment(planner, author);
        long unusedWarmUp = measureThread(planner);

        assertThat(measureThread(planner)).as("statements for one comment").isEqualTo(THREAD_STATEMENTS);
        for (int added = 1; added < LARGE_SET; added++) {
            comment(planner, author);
        }
        assertThat(measureThread(planner)).as("statements for many comments").isEqualTo(THREAD_STATEMENTS);
    }

    private void comment(StoredPlanner planner, User author) {
        commentCommandService.createComment(planner.id(), author.getId(), UUID.randomUUID(),
                new CreateCommentRequest("counted", null));
    }

    private long measureThread(StoredPlanner planner) {
        ThreadStatementCounter.start();
        commentQueryService.getCommentTree(planner.id(), new Viewer.Member(viewerId));
        return ThreadStatementCounter.stop();
    }

    private long measure(CatalogQuery catalogQuery, Pageable pageable) {
        ThreadStatementCounter.start();
        publishedPlannerQueryService.searchPlanners(catalogQuery, pageable, new Viewer.Member(viewerId));
        return ThreadStatementCounter.stop();
    }

    /**
     * Runs the listing once to discard one-time bootstrap statements, then asserts the second
     * run's statement count against the recorded budget.
     *
     * <p>The measured page must carry a row: an empty page skips the per-page batch loads, which
     * would make the budget describe a shape no endpoint serves.</p>
     */
    private void assertFixedStatementCount(Supplier<CatalogQuery> catalogQuery, long expected) {
        assertThat(publishedPlannerQueryService
                .searchPlanners(catalogQuery.get(), ONE_ROW_PAGE, new Viewer.Member(viewerId)).value().getContent())
                .as("the measured page carries a row")
                .isNotEmpty();
        long count = measure(catalogQuery.get(), ONE_ROW_PAGE);
        assertThat(count)
                .as("statement budget for a one-row page")
                .isEqualTo(expected);
    }

    /**
     * Seeds {@link #SMALL_SET} then {@link #LARGE_SET} published planners (each by a distinct
     * author, each carrying votes/comments from the viewer) and asserts the measured
     * statement count does not grow with the row count.
     *
     * <p>A warm-up call precedes each measurement so one-time bootstrap statements do not land
     * only in the small measurement and invert the comparison.</p>
     */
    private void assertConstantStatementCount(LongSupplier measure) {
        assertConstantStatementCount(measure, false);
    }

    private void assertConstantStatementCount(LongSupplier measure, boolean crossRecommendedThreshold) {
        seedPlanners(SMALL_SET, crossRecommendedThreshold);
        long unusedWarmUp = measure.getAsLong(); // warm-up: discard one-time/bootstrap statements
        long smallCount = measure.getAsLong();

        seedPlanners(LARGE_SET - SMALL_SET, crossRecommendedThreshold);
        long largeCount = measure.getAsLong();

        int rowDelta = LARGE_SET - SMALL_SET;
        assertThat(largeCount - smallCount)
                .as("statement growth is at most one per added row")
                .isLessThanOrEqualTo(rowDelta);
    }

    private void seedPlanners(int count, boolean crossRecommendedThreshold) {
        List<UUID> seededIds = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String unique = UUID.randomUUID().toString();
            User author = TestDataFactory.createTestUser(userRepository, "author-" + unique + "@example.com");
            StoredPlanner planner = TestDataFactory.planner(author)
                    .title(SEARCH_MARKER + " planner")
                    .published(true)
                    .save(plannerSeeds);
            TestDataFactory.addToCatalog(plannerSeeds, plannerCatalogService, planner);
            seededIds.add(planner.id());

            plannerSeeds.persist(new PlannerVote(viewerId, planner.id(), VoteType.UP));
            StoredComments.save(transactionManager, plannerCommentRepository, new JdbcTemplate(dataSource), new PlannerComment(planner.id(), viewerId, null, 0), "context comment");
        }

        if (crossRecommendedThreshold) {
            // Lift each planner's upvote counter over the recommended threshold and refresh
            // the derived catalog flag so the recommended listing returns them.
            bumpUpvotesOverThreshold(seededIds);
        }
    }

    private void bumpUpvotesOverThreshold(List<UUID> plannerIds) {
        for (UUID id : plannerIds) {
            plannerSeeds.persist(PlannerStats.builder()
                    .plannerId(id)
                    .upvotes(recommendedThreshold)
                    .build());
            plannerSeeds.underLock(id, plannerCatalogService::refreshRecommended);
        }
    }
}
