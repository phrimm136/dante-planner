package org.danteplanner.backend.integration;

import tools.jackson.databind.ObjectMapper;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.entity.PlannerKeywords;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.searchindex.PlannerContentEntityExtractor;
import org.danteplanner.backend.planner.service.PlannerCatalogService;
import org.danteplanner.backend.planner.service.PlannerPublishingService;
import org.danteplanner.backend.support.FilterRowsSync;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.support.OwnThread;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TransactionSpans;
import org.danteplanner.backend.support.TransactionSpans.Span;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.TestDataFactory.PlannerBuilder;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

class PlannerFilterRowsConcurrencyIT extends ExclusiveDatabaseSupport {

    private static final int ROUNDS = 500;
    private static final int MIN_OVERLAPPING_ROUNDS = ROUNDS / 2;

    private static final String SECOND_CONTENT = IntStream.rangeClosed(1, 8).boxed().reduce(
            TestDataFactory.VALID_CONTENT
                    .replace("\"selectedGiftIds\":[\"9001\"]", "\"selectedGiftIds\":[\"9003\"]"),
            (content, sinner) -> content
                    .replace("{\"id\":\"1%02d01\"".formatted(sinner), "{\"id\":\"1%02d02\"".formatted(sinner))
                    .replace("{\"id\":\"2%02d01\"".formatted(sinner), "{\"id\":\"2%02d02\"".formatted(sinner)),
            (left, right) -> right);

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerStatsRepository statsRepository;

    @Autowired
    private PlannerCatalogService catalogService;

    @Autowired
    private PlannerPublishingService publishingService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private PlannerContentEntityExtractor entityExtractor;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    private User owner;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        emptyPlannerTables(jdbc);
        owner = TestDataFactory.createTestUser(userRepository, "filter-rows-concurrency@example.com");
    }

    @ParameterizedTest
    @EnumSource(Adjacency.class)
    void syncFilterRows_WhenTwoNeverSyncedPlannersShareAnIndexGap_BothCommitEveryRound(Adjacency adjacency)
            throws Exception {
        Instant t = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID base = new UUID(ThreadLocalRandom.current().nextLong(),
                ThreadLocalRandom.current().nextLong(0, Long.MAX_VALUE / 2));
        UUID first = publish(adjacency.position(2, t, base));
        UUID second = publish(adjacency.position(3, t, base));
        for (long offset : List.of(0L, 10L)) {
            FilterRowsSync.syncFilterRows(plannerSeeds, catalogService,
                    publish(adjacency.position(offset, t, base)));
        }
        Set<String> expected = oracleEntities(first);
        Set<String> expectedKeywords = oracleKeywords(first);

        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
        int overlapped = 0;
        try (TransactionSpans.Installed _ = TransactionSpans.install(transactionManager)) {
            for (int round = 0; round < ROUNDS && failures.isEmpty(); round++) {
                clearFilterRows(first, second);
                CyclicBarrier start = new CyclicBarrier(2);
                Span oneSpan = new Span();
                Span twoSpan = new Span();
                Thread one = syncThread(first, start, oneSpan, failures);
                Thread two = syncThread(second, start, twoSpan, failures);
                one.start();
                two.start();
                Hang.ended(one, "round " + round + " finishing its first thread");
                Hang.ended(two, "round " + round + " finishing its second thread");
                if (oneSpan.overlaps(twoSpan)) {
                    overlapped++;
                }
            }
        }

        assertThat(failures).as("no rebuild lost a lock conflict to its neighbour").isEmpty();
        System.out.println("filter rows race (" + adjacency + "): " + overlapped + " of " + ROUNDS
                + " rounds overlapped");
        assertThat(overlapped).as("rounds whose rebuild transactions overlapped").isGreaterThanOrEqualTo(
                MIN_OVERLAPPING_ROUNDS);
        assertThat(indexedEntities(first)).isEqualTo(expected);
        assertThat(indexedEntities(second)).isEqualTo(expected);
        assertThat(expectedKeywords).containsExactlyInAnyOrder("Sinking", "Combustion");
        assertThat(indexedKeywords(first)).isEqualTo(expectedKeywords);
        assertThat(indexedKeywords(second)).isEqualTo(expectedKeywords);
    }

    @Test
    void syncFilterRows_WhenTheContentChangesBetweenTwoConcurrentRebuilds_CommitsEveryRoundWithOnlyTheFinalContentsRows()
            throws Exception {
        UUID planner = publish(new Position(UUID.randomUUID(), Instant.now().truncatedTo(ChronoUnit.MICROS)));
        FilterRowsSync.syncFilterRows(plannerSeeds, catalogService, planner);
        String original = contentOf(planner);
        Set<String> originalRows = oracleEntities(planner);
        jdbc.update("UPDATE planner_content SET content = ? WHERE planner_id = UUID_TO_BIN(?)",
                SECOND_CONTENT, planner.toString());
        Set<String> secondRows = oracleEntities(planner);
        jdbc.update("UPDATE planner_content SET content = ? WHERE planner_id = UUID_TO_BIN(?)",
                original, planner.toString());
        Set<String> changed = new HashSet<>(originalRows);
        changed.removeAll(secondRows);
        assertThat(changed.size() * 2)
                .as("each round's content change swaps about half the key set")
                .isGreaterThanOrEqualTo(originalRows.size() - 4);

        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
        int overlapped = 0;
        try (TransactionSpans.Installed _ = TransactionSpans.install(transactionManager)) {
            for (int round = 0; round < ROUNDS && failures.isEmpty(); round++) {
                String next = round % 2 == 0 ? SECOND_CONTENT : original;
                CyclicBarrier start = new CyclicBarrier(2);
                Span syncSpan = new Span();
                Span writeSpan = new Span();
                Thread syncOnly = syncThread(planner, start, syncSpan, failures);
                Thread writeThenSync = new Thread(() -> {
                    if (awaited(start, failures)) {
                        try {
                            jdbc.update("UPDATE planner_content SET content = ? WHERE planner_id = UUID_TO_BIN(?)",
                                    next, planner.toString());
                            TransactionSpans.within(writeSpan,
                                    () -> FilterRowsSync.syncFilterRows(plannerSeeds, catalogService, planner));
                        } catch (RuntimeException e) {
                            failures.add(e);
                        }
                    }
                }, "write-then-sync");
                writeThenSync.setDaemon(true);
                syncOnly.start();
                writeThenSync.start();
                Hang.ended(syncOnly, "round " + round + " finishing sync-only");
                Hang.ended(writeThenSync, "round " + round + " finishing write-then-sync");
                if (syncSpan.overlaps(writeSpan)) {
                    overlapped++;
                }

                assertThat(indexedEntities(planner)).as("round %d", round).isEqualTo(oracleEntities(planner));
            }
        }

        assertThat(failures).isEmpty();
        System.out.println("filter rows race: " + overlapped + " of " + ROUNDS + " rounds overlapped");
        assertThat(overlapped).as("rounds whose rebuild transactions overlapped").isGreaterThanOrEqualTo(
                MIN_OVERLAPPING_ROUNDS);
    }

    @Test
    void publish_WhenTheContentRowIsLocked_WaitsAtReadCommitted() throws Exception {
        UUID planner = draft(UUID.randomUUID());

        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT planner_id FROM planner_content WHERE planner_id = UUID_TO_BIN(?) FOR UPDATE")) {
                lock.setString(1, planner.toString());
                lock.executeQuery().close();
            }

            CompletableFuture<Void> pass = OwnThread.run(
                    () -> publishingService.publish(owner.getId(), planner));
            try {
                assertThat(LockWaits.await(jdbc, 1, pass::isDone, "the publish waiting on the held content row"))
                        .as("the write waits on the held content row")
                        .first().isEqualTo("READ COMMITTED");
            } finally {
                holder.rollback();
                Hang.get(pass, "the publish after the holder rolls back");
            }
        }
    }

    private Thread syncThread(UUID plannerId, CyclicBarrier start, Span span, List<Throwable> failures) {
        Thread thread = new Thread(() -> {
            if (awaited(start, failures)) {
                try {
                    TransactionSpans.within(span,
                            () -> FilterRowsSync.syncFilterRows(plannerSeeds, catalogService, plannerId));
                } catch (RuntimeException e) {
                    failures.add(e);
                }
            }
        }, "rebuild-" + plannerId);
        thread.setDaemon(true);
        return thread;
    }

    private static boolean awaited(CyclicBarrier start, List<Throwable> failures) {
        try {
            Hang.await(start, "both rebuilds reaching the barrier");
            return true;
        } catch (AssertionError e) {
            failures.add(e);
            return false;
        }
    }

    private UUID publish(Position position) {
        return planner(TestDataFactory.planner(owner).id(position.id()).firstPublishedAt(position.firstPublishedAt())
                .published(true));
    }

    private UUID draft(UUID id) {
        return planner(TestDataFactory.planner(owner).id(id).published(false));
    }

    private UUID planner(PlannerBuilder builder) {
        StoredPlanner planner = builder
                .selectedKeywords(Set.of("Sinking", "Combustion"))
                .save(plannerSeeds);
        plannerSeeds.persist(PlannerStats.builder().plannerId(planner.id()).build());
        return planner.id();
    }

    private void clearFilterRows(UUID... plannerIds) {
        for (UUID plannerId : plannerIds) {
            jdbc.update("DELETE FROM planner_entity_filter WHERE planner_id = UUID_TO_BIN(?)", plannerId.toString());
            jdbc.update("DELETE FROM planner_keyword_filter WHERE planner_id = UUID_TO_BIN(?)", plannerId.toString());
        }
    }

    private String contentOf(UUID plannerId) {
        return jdbc.queryForObject("SELECT content FROM planner_content WHERE planner_id = UUID_TO_BIN(?)",
                String.class, plannerId.toString());
    }

    private Set<String> indexedEntities(UUID plannerId) {
        return Set.copyOf(jdbc.queryForList("SELECT CONCAT(entity_type, ':', entity_id) FROM planner_entity_filter "
                + "WHERE planner_id = UUID_TO_BIN(?)", String.class, plannerId.toString()));
    }

    private Set<String> indexedKeywords(UUID plannerId) {
        return Set.copyOf(jdbc.queryForList("SELECT keyword FROM planner_keyword_filter "
                + "WHERE planner_id = UUID_TO_BIN(?)", String.class, plannerId.toString()));
    }

    private Set<String> oracleKeywords(UUID plannerId) {
        return Set.copyOf(PlannerKeywords.fromContent(contentOf(plannerId)).asSet());
    }

    private Set<String> oracleEntities(UUID plannerId) throws Exception {
        Map<String, Object> row = jdbc.queryForMap("SELECT content, category FROM planner_content "
                + "WHERE planner_id = UUID_TO_BIN(?)", plannerId.toString());
        return entityExtractor.extract(objectMapper.readTree(row.get("content").toString()),
                        MDCategory.fromValue(row.get("category").toString()))
                .stream()
                .map(ref -> ref.type().name() + ":" + ref.id())
                .collect(Collectors.toSet());
    }

    private record Position(UUID id, Instant firstPublishedAt) {
    }

    private enum Adjacency {
        PUBLICATION_TIME {
            @Override
            Position position(long offset, Instant t, UUID base) {
                return new Position(UUID.randomUUID(), t.plus(offset, ChronoUnit.MICROS));
            }
        },
        PLANNER_ID {
            @Override
            Position position(long offset, Instant t, UUID base) {
                return new Position(
                        new UUID(base.getMostSignificantBits(), base.getLeastSignificantBits() + offset), t);
            }
        };

        abstract Position position(long offset, Instant t, UUID base);
    }
}
