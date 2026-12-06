package org.danteplanner.backend.integration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.planner.dto.UpsertPlannerRequest;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.planner.exception.PlannerValidationException.ValidationError;
import org.danteplanner.backend.planner.gamedata.GameDataRegistry;
import org.danteplanner.backend.planner.precondition.ContentVersionValidator;
import org.danteplanner.backend.planner.precondition.PlannerCategoryValidator;
import org.danteplanner.backend.planner.precondition.PlannerLimitValidator;
import org.danteplanner.backend.planner.precondition.PlannerOwnershipValidator;
import org.danteplanner.backend.planner.repository.PlannerContentRepository;
import org.danteplanner.backend.planner.repository.PlannerPublicationRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.service.PlannerAccessGuard;
import org.danteplanner.backend.planner.service.PlannerCatalogService;
import org.danteplanner.backend.planner.service.PlannerCommandService;
import org.danteplanner.backend.planner.sync.SyncVersionValidator;
import org.danteplanner.backend.planner.sync.SyncVersionValidator.WriteMode;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.gamedata.Stage;
import org.danteplanner.backend.planner.validation.ContentRefusal;
import org.danteplanner.backend.planner.validation.PlannerContentValidator;
import org.danteplanner.backend.planner.validation.PlannerDocument;
import org.danteplanner.backend.planner.validation.Season;
import org.danteplanner.backend.planner.validation.floor.FloorRules;
import org.danteplanner.backend.planner.validation.sinner.SinnerIdValidator;
import org.danteplanner.backend.shared.failure.Result;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.UpsertRequests;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class PlannerFirstSaveParseIT extends SharedMySqlContainerSupport {

    private static final UUID DEVICE = UUID.fromString("0b5d1f2e-0000-4000-8000-0000000f1a5e");

    private static final String INVALID_CONTENT = TestDataFactory.VALID_CONTENT.replace(
            "\"identity\":{\"id\":\"10101\"", "\"identity\":{\"id\":\"10199\"");

    private static final String INVALID_CONTENT_ANSWER = "400 VALIDATION_ERROR Invalid planner content structure";

    private static final List<String> PLANNER_TABLES = List.of("planner", "planner_content",
            "planner_publication", "planner_moderation", "planner_stats");

    private static final String CLAIM = "INSERT INTO planner (id, user_id, planner_type, created_at)"
            + " VALUES (UUID_TO_BIN(?), ?, 'MIRROR_DUNGEON', CURRENT_TIMESTAMP(6))";

    private static final String CONTENT_ROW = "INSERT INTO planner_content (planner_id, title, status, category,"
            + " content, content_schema_version, game_content_version, sync_version, last_modified_at)"
            + " VALUES (UUID_TO_BIN(?), 'Winner', 'DRAFT', '5F', '{}', 2, 6, 1, CURRENT_TIMESTAMP(6))";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtTokenService jwtTokenService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DataSource dataSource;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    @Autowired private PlannerCommandService commandService;
    @Autowired private PlannerRepository plannerRepository;
    @Autowired private PlannerContentRepository contentRepository;
    @Autowired private AccountLocks accountLocks;
    @Autowired private PlannerPublicationRepository publicationRepository;
    @Autowired private SinnerIdValidator sinnerIdValidator;
    @Autowired private FloorRules floorRules;
    @Autowired private ContentVersionValidator contentVersionValidator;
    @Autowired private PlannerCatalogService catalogService;
    @Autowired private PlannerAccessGuard accessGuard;
    @Autowired private RestrictionCheck restrictionCheck;
    @Autowired private PlannerCategoryValidator categoryValidator;
    @Autowired private PlannerLimitValidator limitValidator;
    @Autowired private PlannerOwnershipValidator ownershipValidator;
    @Autowired private SyncVersionValidator syncVersionValidator;
    @Autowired private Clock clock;
    @Autowired private GameDataRegistry gameDataRegistry;

    @Value("${planner.max-per-user}")
    private int maxPlannersPerUser;

    @Value("${planner.validation.max-content-size}")
    private int maxContentSize;

    @Value("${planner.validation.max-note-size}")
    private int maxNoteSize;

    private User owner;
    private String token;

    @BeforeEach
    void setUp() {
        owner = TestDataFactory.createTestUser(userRepository, "first-save-parse@example.com");
        token = TestDataFactory.generateAccessToken(jwtTokenService, owner);
    }

    @Test
    void upsert_WhenAFirstSaveWithAnInvalidBodyClaimsItsId_Answers400AndLeavesNoRow() throws Exception {
        UUID id = UUID.randomUUID();

        assertThat(answer(save(id, INVALID_CONTENT))).isEqualTo(INVALID_CONTENT_ANSWER);

        assertThat(rowsOf(id)).containsOnly(0);
        assertThat(activePlanners(owner)).isZero();
    }

    @Test
    void upsert_WhenAnotherUsersUncommittedFirstSaveHoldsTheIdAndTheLosersBodyIsInvalid_AnswersForbiddenNot400()
            throws Exception {
        User other = TestDataFactory.createTestUser(userRepository, "first-save-parse-winner@example.com");
        UUID id = UUID.randomUUID();
        CompletableFuture<MockHttpServletResponse> loser;
        try (Connection winner = dataSource.getConnection()) {
            winner.setAutoCommit(false);
            claim(winner, id, other);
            loser = LockWaits.waiting(LockWaits.holding(winner), () -> save(id, INVALID_CONTENT),
                    "the invalid loser's claim waiting on the uncommitted winner");
            assertThat(loser).as("the loser's INSERT IGNORE waits for the winner's commit").isNotDone();
            winner.commit();
        }

        assertThat(answer(Hang.get(loser, "the invalid loser after the winner commits")))
                .isEqualTo("403 PLANNER_FORBIDDEN User is not authorized to modify planner with id: " + id);
    }

    @Test
    void upsert_WhenTheOwnersOwnFirstSaveOfTheIdCommitsFirstAndTheLosersBodyIsInvalid_AnswersSyncConflictNot400()
            throws Exception {
        UUID id = UUID.randomUUID();
        CompletableFuture<MockHttpServletResponse> loser = readCommitted().execute(status -> {
            commandService.upsertPlanner(owner.getId(), DEVICE, id,
                    UpsertRequests.draft().id(id.toString()).build(), WriteMode.CHECKED);
            CompletableFuture<MockHttpServletResponse> waiting = LockWaits.waiting(jdbc,
                    () -> save(id, INVALID_CONTENT), "the invalid loser waiting on the winner's account lock");
            assertThat(waiting).as("the loser queues behind the uncommitted winner").isNotDone();
            return waiting;
        });

        assertThat(answer(Hang.get(loser, "the invalid loser after the winner commits")))
                .startsWith("409 SYNC_CONFLICT");
    }

    @Test
    void upsertPlanner_WhenAnInvalidFirstSaveQueuesOnTheOwnersRow_HasParsedBeforeWaitingAndAnswersOnceItClaims()
            throws Exception {
        CountingValidator watched = new CountingValidator(objectMapper, maxContentSize, maxNoteSize,
                gameDataRegistry, sinnerIdValidator, floorRules);
        PlannerCommandService service = serviceParsingWith(watched);
        TransactionTemplate readCommitted = readCommitted();
        UUID id = UUID.randomUUID();
        UpsertPlannerRequest request = UpsertRequests.draft().id(id.toString()).content(INVALID_CONTENT).build();

        CompletableFuture<Object> save;
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            lockAccount(holder, owner);
            save = LockWaits.waiting(LockWaits.holding(holder), () -> readCommitted.execute(status ->
                    service.upsertPlanner(owner.getId(), DEVICE, id, request, WriteMode.CHECKED)),
                    "the invalid first save queueing on the owner's row");

            assertThat(save).as("the invalid save waits for its claim before it answers").isNotDone();
            assertThat(watched.parses())
                    .as("the body was parsed before the save asked for the owner's row")
                    .isOne();
            holder.commit();
        }

        Throwable refusal = refusalOf(save);
        assertThat(refusal).isInstanceOfSatisfying(PlannerValidationException.class,
                validation -> assertThat(validation.getSubErrors()).extracting(ValidationError::code)
                        .contains("UNKNOWN_IDENTITY"));
        assertThat(rowsOf(id)).containsOnly(0);
    }

    private static final class CountingValidator extends PlannerContentValidator {

        private final AtomicInteger parses = new AtomicInteger();

        CountingValidator(ObjectMapper objectMapper, int maxContentSize, int maxNoteSize,
                GameDataRegistry gameDataRegistry, SinnerIdValidator sinnerIdValidator, FloorRules floorRules) {
            super(objectMapper, maxContentSize, maxNoteSize, gameDataRegistry, sinnerIdValidator, floorRules);
        }

        @Override
        public Result<PlannerDocument, ContentRefusal> parse(String raw, MDCategory category, Season season,
                Stage stage) {
            parses.incrementAndGet();
            return super.parse(raw, category, season, stage);
        }

        int parses() {
            return parses.get();
        }
    }

    private TransactionTemplate readCommitted() {
        TransactionTemplate readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return readCommitted;
    }

    private PlannerCommandService serviceParsingWith(PlannerContentValidator validator) {
        return new PlannerCommandService(plannerRepository, contentRepository, accountLocks, publicationRepository,
                validator, contentVersionValidator, catalogService, accessGuard, restrictionCheck, categoryValidator,
                limitValidator, ownershipValidator, syncVersionValidator, objectMapper, clock, maxPlannersPerUser,
                gameDataRegistry.plannerVersions().schemaVersion());
    }

    private static Throwable refusalOf(CompletableFuture<Object> save) {
        try {
            Hang.get(save, "the invalid first save after the holder commits");
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        throw new AssertionError("the invalid first save was accepted");
    }

    private static void lockAccount(Connection holder, User user) throws Exception {
        try (PreparedStatement lock = holder.prepareStatement("SELECT id FROM users WHERE id = ? FOR UPDATE")) {
            lock.setLong(1, user.getId());
            lock.executeQuery().close();
        }
    }

    private static void claim(Connection winner, UUID id, User user) throws Exception {
        try (PreparedStatement claim = winner.prepareStatement(CLAIM)) {
            claim.setString(1, id.toString());
            claim.setLong(2, user.getId());
            claim.executeUpdate();
        }
        try (PreparedStatement content = winner.prepareStatement(CONTENT_ROW)) {
            content.setString(1, id.toString());
            content.executeUpdate();
        }
    }

    private List<Integer> rowsOf(UUID id) {
        return PLANNER_TABLES.stream()
                .map(table -> jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE "
                        + (table.equals("planner") ? "id" : "planner_id") + " = UUID_TO_BIN(?)",
                        Integer.class, id.toString()))
                .toList();
    }

    private int activePlanners(User user) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM planner p JOIN planner_content c ON c.planner_id = p.id"
                + " WHERE p.user_id = ? AND c.deleted_at IS NULL", Integer.class, user.getId());
    }

    private String answer(MockHttpServletResponse response) {
        try {
            JsonNode problem = objectMapper.readTree(response.getContentAsString());
            return response.getStatus() + " " + problem.path("code").asString() + " "
                    + problem.path("detail").asString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private MockHttpServletResponse save(UUID id, String content) {
        try {
            return mockMvc.perform(put("/api/planner/md/{id}", id)
                            .cookie(AuthCookies.accessToken(token))
                            .with(withAllowedOrigin())
                            .contentType(APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    UpsertRequests.draft().id(id.toString()).content(content).build())))
                    .andReturn().getResponse();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
