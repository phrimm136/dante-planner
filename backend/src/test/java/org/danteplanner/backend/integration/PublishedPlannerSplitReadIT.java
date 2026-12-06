package org.danteplanner.backend.integration;

import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.springframework.jdbc.core.JdbcTemplate;
import org.danteplanner.backend.support.PlannerContentRows;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.Cookie;
import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.entity.PlannerVote;
import org.danteplanner.backend.planner.entity.VoteType;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.repository.PlannerVoteRepository;
import org.danteplanner.backend.planner.repository.ViewFlushBatchRepository;
import org.danteplanner.backend.planner.scheduler.ViewCountFlushJob;
import org.danteplanner.backend.planner.scheduler.ViewFlushBatchCleanupJob;
import org.danteplanner.backend.planner.service.PlannerSubscriptionService;
import org.danteplanner.backend.planner.service.RedisViewRecorder;
import org.danteplanner.backend.shared.util.ViewerHashUtil;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.AccountRows;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.Spliterators;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.danteplanner.backend.support.OriginMockMvcSupport.withAllowedOrigin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class PublishedPlannerSplitReadIT extends SharedMySqlContainerSupport {

    private static final String BUFFER_KEY = "views:buffer";
    private static final String BATCH_KEY_PREFIX = "views:batch:";
    private static final String BATCHES_KEY = "views:batches";
    private static final String BATCH_FAILED_COUNTER = "views.flush.batch.failed";
    private static final int VIEW_RECORD_CAPACITY = 30;
    private static final long PUBLIC_READ_CAPACITY = 120;
    private static final long PLANNER_STATS_CAPACITY = 120;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;


    @Autowired

    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlannerStatsRepository plannerStatsRepository;

    @Autowired
    private PlannerVoteRepository plannerVoteRepository;

    @Autowired
    private PlannerSubscriptionService subscriptionService;

    @Autowired
    private ViewFlushBatchRepository viewFlushBatchRepository;

    @Autowired
    private ViewCountFlushJob viewCountFlushJob;

    @Autowired
    private ViewFlushBatchCleanupJob viewFlushBatchCleanupJob;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private RedisViewRecorder redisViewRecorder;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private ProxyManager<byte[]> rateLimitProxyManager;

    private User owner;
    private User viewer;
    private StoredPlanner published;

    @BeforeEach
    void setUp() {
        owner = TestDataFactory.createTestUser(userRepository, "split-read-owner@example.com");
        viewer = TestDataFactory.createTestUser(userRepository, "split-read-viewer@example.com");
        published = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
    }

    private Cookie authOf(User user) {
        return AuthCookies.accessToken(TestDataFactory.generateAccessToken(jwtTokenService, user));
    }

    private int viewCountOf(UUID plannerId) {
        return plannerStatsRepository.findById(plannerId).map(PlannerStats::getViewCount).orElse(0);
    }

    private static String seenKey(LocalDate viewDate, UUID plannerId, String viewerHash) {
        return "views:seen:" + viewDate + ":" + plannerId + ":" + viewerHash;
    }

    private void assertNoSeenKeyForViewer(UUID plannerId, LocalDate before, LocalDate after) {
        String hash = ViewerHashUtil.hashForAuthenticatedUser(viewer.getId(), plannerId);
        assertThat(redisTemplate.hasKey(seenKey(before, plannerId, hash))).isFalse();
        assertThat(redisTemplate.hasKey(seenKey(after, plannerId, hash))).isFalse();
    }

    private static Set<String> fieldNames(JsonNode node) {
        return Set.copyOf(StreamSupport.stream(
                Spliterators.spliteratorUnknownSize(node.propertyNames().iterator(), 0), false).toList());
    }

    @Test
    void viewCount_WhenSameUserPostsTwiceInOneDay_BuffersOneViewUnderOneExpiringSeenKey() throws Exception {
        UUID plannerId = published.id();
        LocalDate before = LocalDate.now(ZoneOffset.UTC);

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", plannerId).with(withAllowedOrigin())
                            .cookie(authOf(viewer)))
                    .andExpect(status().isNoContent());
        }
        LocalDate after = LocalDate.now(ZoneOffset.UTC);

        assertThat(redisTemplate.opsForHash().get(BUFFER_KEY, plannerId.toString())).isEqualTo("1");

        String hash = ViewerHashUtil.hashForAuthenticatedUser(viewer.getId(), plannerId);
        List<String> seen = Stream.of(seenKey(before, plannerId, hash), seenKey(after, plannerId, hash))
                .distinct()
                .filter(candidate -> Boolean.TRUE.equals(redisTemplate.hasKey(candidate)))
                .toList();
        assertThat(seen).hasSize(1);
        String key = seen.get(0);
        assertThat(redisTemplate.getExpire(key)).isGreaterThanOrEqualTo(86_400L - 5L);
    }

    @Test
    void viewCount_WhenNoUserAgentIsSent_RecordsTheHashOfAnEmptyAgent() throws Exception {
        UUID plannerId = published.id();
        LocalDate before = LocalDate.now(ZoneOffset.UTC);

        mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", plannerId).with(withAllowedOrigin())
                        .with(request -> {
                            request.setRemoteAddr("203.0.113.7");
                            return request;
                        }))
                .andExpect(status().isNoContent());
        LocalDate after = LocalDate.now(ZoneOffset.UTC);

        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(("ip:203.0.113.7::" + plannerId).getBytes(StandardCharsets.UTF_8)));
        assertThat(Stream.of(seenKey(before, plannerId, hash), seenKey(after, plannerId, hash)))
                .anyMatch(candidate -> Boolean.TRUE.equals(redisTemplate.hasKey(candidate)));
    }

    @Test
    void flush_WhenBufferHoldsAView_AppliesItAndClearsTheBuffer() throws Exception {
        UUID plannerId = published.id();
        int before = viewCountOf(plannerId);

        mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", plannerId).with(withAllowedOrigin())
                        .cookie(authOf(viewer)))
                .andExpect(status().isNoContent());
        viewCountFlushJob.flush();

        assertThat(viewCountOf(plannerId)).isEqualTo(before + 1);
        assertThat(redisTemplate.opsForHash().hasKey(BUFFER_KEY, plannerId.toString())).isFalse();
    }

    @Test
    void flush_WhenLeftoverBatchIsAlreadyRecorded_DeletesItWithoutReapplying() {
        UUID plannerId = published.id();
        UUID batchId = UUID.randomUUID();
        String batchKey = BATCH_KEY_PREFIX + batchId;
        transactionTemplate.executeWithoutResult(status -> viewFlushBatchRepository.insertBatch(batchId));
        redisTemplate.opsForHash().put(batchKey, plannerId.toString(), "5");
        redisTemplate.opsForSet().add(BATCHES_KEY, batchId.toString());
        int before = viewCountOf(plannerId);

        viewCountFlushJob.flush();

        assertThat(redisTemplate.hasKey(batchKey)).isFalse();
        assertThat(viewCountOf(plannerId)).isEqualTo(before);
    }

    @Test
    void flush_WhenLeftoverBatchIsNotRecorded_AppliesRecordsAndDeletesIt() {
        UUID plannerId = published.id();
        UUID batchId = UUID.randomUUID();
        String batchKey = BATCH_KEY_PREFIX + batchId;
        redisTemplate.opsForHash().put(batchKey, plannerId.toString(), "5");
        redisTemplate.opsForSet().add(BATCHES_KEY, batchId.toString());
        int before = viewCountOf(plannerId);

        viewCountFlushJob.flush();

        assertThat(viewCountOf(plannerId)).isEqualTo(before + 5);
        assertThat(viewFlushBatchRepository.existsById(batchId)).isTrue();
        assertThat(redisTemplate.hasKey(batchKey)).isFalse();
    }

    @Test
    void stats_WhenPublished_ReturnsTheCountsWithNoStore() throws Exception {
        UUID plannerId = published.id();
        transactionTemplate.executeWithoutResult(status -> {
            plannerStatsRepository.incrementViewCountBy(plannerId, 4);
            plannerStatsRepository.incrementUpvotes(plannerId);
            plannerStatsRepository.incrementCommentCount(plannerId);
        });
        PlannerStats stats = plannerStatsRepository.findById(plannerId).orElseThrow();

        MvcResult result = mockMvc.perform(get("/api/planner/md/published/{id}/stats", plannerId))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.viewCount").value(stats.getViewCount()))
                .andExpect(jsonPath("$.upvotes").value(stats.getUpvotes()))
                .andExpect(jsonPath("$.commentCount").value(stats.getCommentCount()))
                .andReturn();

        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(fieldNames(body)).containsExactlyInAnyOrder("viewCount", "upvotes", "commentCount");
    }

    @Test
    void flags_WhenNonOwnerUpvotedAndSubscribed_ReturnsTrueTrueFalseWithNoStore() throws Exception {
        UUID plannerId = published.id();
        plannerSeeds.persist(new PlannerVote(viewer.getId(), plannerId, VoteType.UP));
        plannerSeeds.subscribe(viewer.getId(), plannerId);

        MvcResult result = mockMvc.perform(get("/api/planner/md/published/{id}/flags", plannerId)
                        .cookie(authOf(viewer)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.hasUpvoted").value(true))
                .andExpect(jsonPath("$.isSubscribed").value(true))
                .andExpect(jsonPath("$.ownerNotificationsEnabled").value(false))
                .andReturn();

        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(fieldNames(body))
                .containsExactlyInAnyOrder("hasUpvoted", "isSubscribed", "ownerNotificationsEnabled");
    }

    @Test
    void flags_WhenOwnerUpvotedAndSubscribed_CarriesTheOwnerNotificationSetting() throws Exception {
        UUID plannerId = published.id();
        plannerSeeds.persist(new PlannerVote(owner.getId(), plannerId, VoteType.UP));
        plannerSeeds.subscribe(owner.getId(), plannerId);

        mockMvc.perform(get("/api/planner/md/published/{id}/flags", plannerId).cookie(authOf(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasUpvoted").value(true))
                .andExpect(jsonPath("$.isSubscribed").value(true))
                .andExpect(jsonPath("$.ownerNotificationsEnabled").value(published.ownerNotifications() == NotificationSetting.ON));
    }

    @Test
    void flags_WhenAnonymous_ReturnsAllFalse() throws Exception {
        mockMvc.perform(get("/api/planner/md/published/{id}/flags", published.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasUpvoted").value(false))
                .andExpect(jsonPath("$.isSubscribed").value(false))
                .andExpect(jsonPath("$.ownerNotificationsEnabled").value(false));
    }

    @Test
    void splitEndpoints_WhenPlannerUnpublished_AnswerTheDetailReadNotFound() throws Exception {
        UUID plannerId = TestDataFactory.createTestPlanner(plannerSeeds, owner, false).id();
        String detail = "Planner not found with id: " + plannerId;

        mockMvc.perform(get("/api/planner/md/published/{id}", plannerId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PLANNER_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value(detail));

        for (String path : List.of("stats", "flags")) {
            mockMvc.perform(get("/api/planner/md/published/{id}/" + path, plannerId).cookie(authOf(viewer)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("PLANNER_NOT_FOUND"))
                    .andExpect(jsonPath("$.detail").value(detail));
        }
        LocalDate before = LocalDate.now(ZoneOffset.UTC);
        mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", plannerId).with(withAllowedOrigin())
                        .cookie(authOf(viewer)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PLANNER_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value(detail));
        LocalDate after = LocalDate.now(ZoneOffset.UTC);

        assertThat(redisTemplate.opsForHash().hasKey(BUFFER_KEY, plannerId.toString())).isFalse();
        assertNoSeenKeyForViewer(plannerId, before, after);
    }

    @Test
    void viewCount_WhenAnonymous_Returns204AndBuffersTheView() throws Exception {
        UUID plannerId = published.id();

        mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", plannerId).with(withAllowedOrigin())
                        .cookie(AuthCookies.freshDeviceId()))
                .andExpect(status().isNoContent());

        assertThat(redisTemplate.opsForHash().get(BUFFER_KEY, plannerId.toString())).isEqualTo("1");
    }

    @Test
    void flush_WhenBatchKeyIsNotRegistered_LeavesItUnreplayed() {
        UUID plannerId = published.id();
        UUID batchId = UUID.randomUUID();
        String batchKey = BATCH_KEY_PREFIX + batchId;
        redisTemplate.opsForHash().put(batchKey, plannerId.toString(), "5");
        int before = viewCountOf(plannerId);
        try {
            assertThat(redisViewRecorder.leftoverBatchIds())
                    .extracting(Object::toString)
                    .doesNotContain(batchId.toString());

            viewCountFlushJob.flush();

            assertThat(viewCountOf(plannerId)).isEqualTo(before);
            assertThat(redisTemplate.hasKey(batchKey)).isTrue();
        } finally {
            redisTemplate.delete(batchKey);
        }
    }

    @Test
    void flush_WhenARegisteredBatchCannotBeApplied_CountsItAndStillFlushesTheBuffer() throws Exception {
        UUID plannerId = published.id();
        String poison = "not-a-batch-id-" + UUID.randomUUID();
        redisTemplate.opsForSet().add(BATCHES_KEY, poison);
        try {
            mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", plannerId).with(withAllowedOrigin())
                            .cookie(authOf(viewer)))
                    .andExpect(status().isNoContent());
            int before = viewCountOf(plannerId);
            double failedBefore = batchFailedCount();

            viewCountFlushJob.flush();

            assertThat(batchFailedCount() - failedBefore).isEqualTo(1.0);
            assertThat(viewCountOf(plannerId)).isEqualTo(before + 1);
            assertThat(redisTemplate.opsForHash().hasKey(BUFFER_KEY, plannerId.toString())).isFalse();
        } finally {
            redisTemplate.opsForSet().remove(BATCHES_KEY, poison);
        }
    }

    @Test
    void splitEndpoints_WhenContentSoftDeleted_AnswerTheDetailReadNotFound() throws Exception {
        PlannerContentRows.markDeleted(jdbcTemplate, published.id());

        assertHiddenFromEveryReadPath(published.id());
    }

    @Test
    void splitEndpoints_WhenTakenDownByModerator_AnswerTheDetailReadNotFound() throws Exception {
        User moderator = TestDataFactory.createModerator(userRepository, "split-read-moderator@example.com");
        mockMvc.perform(post("/api/moderation/planner/{id}/takedown", published.id()).with(withAllowedOrigin())
                        .cookie(authOf(moderator))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Content violates community guidelines\"}"))
                .andExpect(status().isOk());

        assertHiddenFromEveryReadPath(published.id());
    }

    @Test
    void splitEndpoints_WhenOwnerDeactivated_AnswerTheDetailReadNotFound() throws Exception {
        AccountRows.softDelete(transactionTemplate, userRepository,
                owner.getId(), Instant.now(), Instant.now().plusSeconds(86_400L * 30));

        assertHiddenFromEveryReadPath(published.id());
    }

    private void assertHiddenFromEveryReadPath(UUID plannerId) throws Exception {
        String detail = "Planner not found with id: " + plannerId;

        mockMvc.perform(get("/api/planner/md/published/{id}", plannerId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PLANNER_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value(detail));
        for (String path : List.of("stats", "flags")) {
            mockMvc.perform(get("/api/planner/md/published/{id}/" + path, plannerId).cookie(authOf(viewer)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("PLANNER_NOT_FOUND"))
                    .andExpect(jsonPath("$.detail").value(detail));
        }
        LocalDate before = LocalDate.now(ZoneOffset.UTC);
        mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", plannerId).with(withAllowedOrigin())
                        .cookie(authOf(viewer)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PLANNER_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value(detail));
        LocalDate after = LocalDate.now(ZoneOffset.UTC);

        assertThat(redisTemplate.opsForHash().hasKey(BUFFER_KEY, plannerId.toString())).isFalse();
        assertNoSeenKeyForViewer(plannerId, before, after);
    }

    private double batchFailedCount() {
        Counter counter = meterRegistry.find(BATCH_FAILED_COUNTER).counter();
        return counter == null ? 0.0 : counter.count();
    }

    @Test
    void viewCount_WhenClientExhaustsViewRecordBudget_LeavesPublicReadAndPlannerStatsBudgetsWhole() throws Exception {
        UUID deviceId = UUID.randomUUID();
        Cookie device = AuthCookies.deviceId(deviceId);
        String viewRecordKey = "device:" + deviceId + ":view-record";
        mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", published.id()).with(withAllowedOrigin())
                        .cookie(device))
                .andExpect(status().isNoContent());
        assertThat(availableTokens(viewRecordKey, VIEW_RECORD_CAPACITY)).isEqualTo(VIEW_RECORD_CAPACITY - 1);
        bucket(viewRecordKey, VIEW_RECORD_CAPACITY).tryConsumeAsMuchAsPossible();

        mockMvc.perform(post("/api/planner/md/published/{id}/viewcount", published.id()).with(withAllowedOrigin())
                        .cookie(device))
                .andExpect(status().isTooManyRequests());

        assertThat(availableTokens("device:" + deviceId + ":public-read", PUBLIC_READ_CAPACITY))
                .isEqualTo(PUBLIC_READ_CAPACITY);
        assertThat(availableTokens("device:" + deviceId + ":planner-stats", PLANNER_STATS_CAPACITY))
                .isEqualTo(PLANNER_STATS_CAPACITY);
    }

    private long availableTokens(String key, long capacity) {
        return bucket(key, capacity).getAvailableTokens();
    }

    private BucketProxy bucket(String key, long capacity) {
        BucketConfiguration configuration = BucketConfiguration.builder()
                .addLimit(Bandwidth.builder().capacity(capacity)
                        .refillGreedy(capacity, Duration.ofSeconds(60)).build())
                .build();
        return rateLimitProxyManager.builder()
                .build(key.getBytes(StandardCharsets.UTF_8), () -> configuration);
    }

    @Test
    void cleanupAppliedBatches_WhenRedisListsAnExpiredBatch_KeepsItsRecord() {
        UUID listed = batchAppliedDaysAgo(30);
        UUID unlisted = batchAppliedDaysAgo(30);
        redisTemplate.opsForSet().add(BATCHES_KEY, listed.toString());
        try {
            viewFlushBatchCleanupJob.cleanupAppliedBatches();

            assertThat(viewFlushBatchRepository.existsById(listed)).isTrue();
            assertThat(viewFlushBatchRepository.existsById(unlisted)).isFalse();
        } finally {
            redisTemplate.opsForSet().remove(BATCHES_KEY, listed.toString());
        }
    }

    @Test
    void cleanupAppliedBatches_WhenTheRedisSetHoldsANonUuidMember_StillPurgesExpiredRecords() {
        String poison = "not-a-batch-id-" + UUID.randomUUID();
        redisTemplate.opsForSet().add(BATCHES_KEY, poison);
        UUID unlisted = batchAppliedDaysAgo(30);
        try {
            assertThatCode(viewFlushBatchCleanupJob::cleanupAppliedBatches).doesNotThrowAnyException();

            assertThat(viewFlushBatchRepository.existsById(unlisted)).isFalse();
        } finally {
            redisTemplate.opsForSet().remove(BATCHES_KEY, poison);
        }
    }

    private UUID batchAppliedDaysAgo(int days) {
        UUID batchId = UUID.randomUUID();
        transactionTemplate.executeWithoutResult(status -> viewFlushBatchRepository.insertBatch(batchId));
        jdbcTemplate.update("UPDATE view_flush_batches SET applied_at = ? WHERE batch_id = UUID_TO_BIN(?)",
                Timestamp.from(Instant.now().minus(days, ChronoUnit.DAYS)), batchId.toString());
        return batchId;
    }
}
