package org.danteplanner.backend.integration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.TransactionSpans;
import org.danteplanner.backend.support.TransactionSpans.Span;
import org.danteplanner.backend.support.UpsertRequests;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Upsert conflict seam. Two owner saves of one planner that both present the current
 * {@code syncVersion} serialize on the planner's content row lock: the first commits, and the
 * second reads the winner's committed version and loses at the version check with 409
 * SYNC_CONFLICT, never as a concurrent-write race or a 503.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class PlannerUpsertConflictIT extends SharedMySqlContainerSupport {

    private static final int ATTEMPTS = 30;
    private static final int MIN_OVERLAPPING_ATTEMPTS = ATTEMPTS / 2;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerRepository plannerRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private User owner;
    private String token;
    private StoredPlanner planner;

    @BeforeEach
    void setUp() {
        owner = TestDataFactory.createTestUser(userRepository, "owner@example.com");
        token = TestDataFactory.generateAccessToken(jwtTokenService, owner);
        planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, false);
    }


    private String body(Long syncVersion, String title) throws Exception {
        return objectMapper.writeValueAsString(UpsertRequests.resending(planner)
                .title(title)
                .syncVersion(syncVersion)
                .build());
    }

    private MockHttpServletResponse doPut(Long syncVersion, String title) throws Exception {
        return mockMvc.perform(put("/api/planner/md/{id}", planner.id())
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin())
                        .contentType(APPLICATION_JSON)
                        .content(body(syncVersion, title)))
                .andReturn().getResponse();
    }

    @Test
    void upsert_WhenTwoSavesPresentTheSameCurrentVersion_OneSucceedsAndTheOtherGetsSyncConflictWithTheWinnersVersion()
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        int overlapped = 0;
        try (TransactionSpans.Installed _ = TransactionSpans.install(transactionManager)) {
            for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                long current = plannerRepository.findAggregate(planner.id()).orElseThrow().content().syncVersion();
                String title = "Conflict Test " + attempt;
                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<Timed> a = pool.submit(() -> raced(barrier, current, title));
                Future<Timed> b = pool.submit(() -> raced(barrier, current, title));
                Timed first = Hang.get(a, "the first racing save");
                Timed second = Hang.get(b, "the second racing save");

                if (first.span().overlaps(second.span())) {
                    overlapped++;
                }
                List<MockHttpServletResponse> responses = List.of(first.response(), second.response());
                assertThat(responses).extracting(MockHttpServletResponse::getStatus)
                        .as("attempt %d", attempt)
                        .containsExactlyInAnyOrder(200, 409);
                boolean firstWon = first.response().getStatus() == 200;
                MockHttpServletResponse winner = firstWon ? first.response() : second.response();
                MockHttpServletResponse loser = firstWon ? second.response() : first.response();
                JsonNode problem = objectMapper.readTree(loser.getContentAsString());
                assertThat(problem.path("code").asString()).as("attempt %d", attempt).isEqualTo("SYNC_CONFLICT");
                assertThat(problem.path("serverVersion").asLong())
                        .as("attempt %d: the loser is told the winner's new version", attempt)
                        .isEqualTo(objectMapper.readTree(winner.getContentAsString()).path("syncVersion").asLong())
                        .isGreaterThan(current);
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.println("upsert conflict race: " + overlapped + " of " + ATTEMPTS + " attempts overlapped");
        assertThat(overlapped)
                .as("attempts whose two save transactions overlapped, so the second waited on the first's lock")
                .isGreaterThanOrEqualTo(MIN_OVERLAPPING_ATTEMPTS);
    }

    @Test
    void upsert_WhenTwoFirstSavesOfOneIdRace_TheLoserAnswersAsTheSameSaveSentAfterTheWinner() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<String> defects = new ArrayList<>();
        try {
            for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                UUID id = UUID.randomUUID();
                List<String> titles = attempt % 2 == 0 ? List.of("First save", "First save")
                        : List.of("First save A", "First save B");
                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<MockHttpServletResponse> a = pool.submit(() -> firstSave(barrier, id, titles.get(0)));
                Future<MockHttpServletResponse> b = pool.submit(() -> firstSave(barrier, id, titles.get(1)));
                List<MockHttpServletResponse> responses = List.of(
                        Hang.get(a, "the first racing create"), Hang.get(b, "the second racing create"));

                List<Integer> created = responses.stream().map(MockHttpServletResponse::getStatus)
                        .filter(status -> status == 201).toList();
                if (created.size() != 1) {
                    defects.add(attempt + ": statuses " + responses.stream().map(this::answer).toList());
                    continue;
                }
                int winner = responses.get(0).getStatus() == 201 ? 0 : 1;
                String raced = answer(responses.get(1 - winner));
                String sequential = sequentialAnswer(titles.get(winner), titles.get(1 - winner));
                if (!raced.equals(sequential)) {
                    defects.add(attempt + ": the loser answered " + raced + ", sent after the winner " + sequential);
                }
                for (String table : List.of("planner", "planner_content", "planner_publication",
                        "planner_moderation", "planner_stats")) {
                    String key = table.equals("planner") ? "id" : "planner_id";
                    int rows = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + key
                            + " = UUID_TO_BIN(?)", Integer.class, id.toString());
                    if (rows != 1) {
                        defects.add(attempt + ": " + rows + " rows in " + table);
                    }
                }
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void upsert_WhenAnotherUsersFirstSaveOfTheIdIsUncommitted_WaitsForItAndAnswersForbiddenOnceItCommits()
            throws Exception {
        User other = TestDataFactory.createTestUser(userRepository, "claim-winner@example.com");
        UUID id = UUID.randomUUID();
        Future<MockHttpServletResponse> loser;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            try (Connection winner = jdbcTemplate.getDataSource().getConnection()) {
                winner.setAutoCommit(false);
                try (PreparedStatement claim = winner.prepareStatement("INSERT INTO planner (id, user_id, planner_type,"
                        + " created_at) VALUES (UUID_TO_BIN(?), ?, 'MIRROR_DUNGEON', CURRENT_TIMESTAMP(6))")) {
                    claim.setString(1, id.toString());
                    claim.setLong(2, other.getId());
                    claim.executeUpdate();
                }
                loser = LockWaits.waiting(LockWaits.holding(winner), pool, () -> {
                    try {
                        return save(id, "Second");
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }, "the loser's claim waiting on the uncommitted winner");
                assertThat(loser).as("the loser's INSERT IGNORE waits for the winner's commit").isNotDone();
                try (PreparedStatement content = winner.prepareStatement(CONTENT_ROW)) {
                    content.setString(1, id.toString());
                    content.executeUpdate();
                }
                winner.commit();
            }

            assertThat(answer(Hang.get(loser, "the loser after the winner commits"))).isEqualTo("403 PLANNER_FORBIDDEN");
        } finally {
            pool.shutdownNow();
        }
        assertThat(ownerOf(id)).isEqualTo(other.getId());
    }

    @Test
    void upsert_WhenAnotherUsersPlannerIsLockedByItsOwnersPurge_AnswersForbiddenWithoutWaitingOnTheRow()
            throws Exception {
        User other = TestDataFactory.createTestUser(userRepository, "purged-owner@example.com");
        StoredPlanner foreign = TestDataFactory.createTestPlanner(plannerSeeds, other, false);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection purge = jdbcTemplate.getDataSource().getConnection()) {
            purge.setAutoCommit(false);
            try (PreparedStatement lock = purge.prepareStatement(
                    "SELECT planner_id FROM planner_content WHERE planner_id = UUID_TO_BIN(?) FOR UPDATE")) {
                lock.setString(1, foreign.id().toString());
                lock.executeQuery().close();
            }
            Future<MockHttpServletResponse> save = pool.submit(() -> save(foreign.id(), "Collision"));

            assertThat(answer(Hang.get(save, "the foreign save while the owner's rows are locked")))
                    .isEqualTo("403 PLANNER_FORBIDDEN");
            purge.rollback();
        } finally {
            pool.shutdownNow();
        }
    }

    private static final String CONTENT_ROW = "INSERT INTO planner_content (planner_id, title, status, category,"
            + " content, content_schema_version, game_content_version, sync_version, last_modified_at)"
            + " VALUES (UUID_TO_BIN(?), 'Winner', 'DRAFT', '5F', '{}', 2, 6, 1, CURRENT_TIMESTAMP(6))";

    private Long ownerOf(UUID id) {
        return jdbcTemplate.queryForObject("SELECT user_id FROM planner WHERE id = UUID_TO_BIN(?)", Long.class,
                id.toString());
    }

    private String sequentialAnswer(String winnerTitle, String loserTitle) throws Exception {
        UUID fresh = UUID.randomUUID();
        MockHttpServletResponse first = save(fresh, winnerTitle);
        assertThat(first.getStatus()).as("the sequential first save creates").isEqualTo(201);
        return answer(save(fresh, loserTitle));
    }

    private String answer(MockHttpServletResponse response) {
        try {
            return response.getStatus() + " " + (response.getStatus() >= 400
                    ? objectMapper.readTree(response.getContentAsString()).path("code").asString()
                    : "");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private MockHttpServletResponse firstSave(CyclicBarrier barrier, UUID id, String title) throws Exception {
        Hang.await(barrier, "both creates reaching the barrier");
        return save(id, title);
    }

    private MockHttpServletResponse save(UUID id, String title) throws Exception {
        return mockMvc.perform(put("/api/planner/md/{id}", id)
                        .cookie(AuthCookies.accessToken(token))
                        .with(withAllowedOrigin())
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                UpsertRequests.draft().id(id.toString()).title(title).build())))
                .andReturn().getResponse();
    }

    private record Timed(MockHttpServletResponse response, Span span) {
    }

    private Timed raced(CyclicBarrier barrier, long syncVersion, String title) throws Exception {
        Hang.await(barrier, "both saves reaching the barrier");
        Span span = new Span();
        AtomicReference<MockHttpServletResponse> response = new AtomicReference<>();
        TransactionSpans.within(span, () -> {
            try {
                response.set(doPut(syncVersion, title));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        return new Timed(response.get(), span);
    }
}
