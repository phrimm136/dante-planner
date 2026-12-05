package org.danteplanner.backend.integration;

import java.util.stream.Collectors;
import java.util.Set;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.springframework.beans.factory.annotation.Value;
import org.danteplanner.backend.planner.entity.VoteType;
import org.danteplanner.backend.planner.service.PlannerEngagementService;
import org.danteplanner.backend.support.FilterRowsSync;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.UpsertRequests;
import org.danteplanner.backend.planner.sync.SyncVersionValidator.WriteMode;
import org.danteplanner.backend.planner.service.PlannerCommandService;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerKeywords;
import org.danteplanner.backend.planner.entity.PlannerCatalog;
import org.danteplanner.backend.planner.dto.UpsertPlannerRequest;
import org.danteplanner.backend.planner.api.PlannerNotFoundException;
import org.danteplanner.backend.planner.entity.PlannerModeration;
import org.danteplanner.backend.planner.entity.PlannerPublication;
import org.danteplanner.backend.planner.repository.PlannerModerationRepository;
import org.danteplanner.backend.planner.repository.PlannerPublicationRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.danteplanner.backend.moderation.api.Listing;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.moderation.dto.HidePlannerRequest;
import org.danteplanner.backend.moderation.service.PlannerModerationService;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.exception.PlannerForbiddenException;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.service.PlannerPublishingService;
import org.danteplanner.backend.planner.service.PlannerSubscriptionService;
import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.Rejections.assertRejected;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class PlannerStateRaceIT extends SharedMySqlContainerSupport {

    private static final int ROUNDS = 20;
    private static final int SUBSCRIBES = 8;
    private static final UUID DEVICE = UUID.fromString("0b5d1f2e-0000-4000-8000-00000000beef");

    @Autowired private UserRepository userRepository;
    @Autowired private PlannerRepository plannerRepository;
    @Autowired private PlannerSeeds plannerSeeds;
    @Autowired private PlannerStatsRepository statsRepository;
    @Autowired private PlannerCatalogRepository catalogRepository;
    @Autowired private PlannerPublicationRepository publicationRepository;
    @Autowired private PlannerModerationRepository moderationRepository;
    @Autowired private PlannerPublishingService publishingService;
    @Autowired private PlannerCommandService commandService;
    @Autowired private PlannerSubscriptionService subscriptionService;
    @Autowired private PlannerModerationService moderationService;
    @Autowired private PlannerEngagementService engagementService;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private JdbcTemplate jdbc;

    @Value("${planner.recommended-threshold}")
    private int recommendedThreshold;

    private static final String PUBLICATION_ROW =
            "SELECT planner_id FROM planner_publication WHERE planner_id = UUID_TO_BIN(?) FOR UPDATE";
    private static final String MODERATION_ROW =
            "SELECT planner_id FROM planner_moderation WHERE planner_id = UUID_TO_BIN(?) FOR UPDATE";
    private static final String CATALOG_ROW =
            "SELECT planner_id FROM planner_catalog WHERE planner_id = UUID_TO_BIN(?) FOR UPDATE";

    private User owner;
    private User moderator;

    @BeforeEach
    void setUp() {
        owner = TestDataFactory.createTestUser(userRepository, "state-race-owner@example.com");
        moderator = TestDataFactory.createModerator(userRepository, "state-race-moderator@example.com");
    }

    @Test
    void publish_WhenRepeatedAcrossAnUnpublish_RecordsOneEventAndKeepsTheFirstStamp() {
        UUID id = draft();

        assertThat(publishingService.publish(owner.getId(), id).published()).isTrue();
        Instant firstStamp = publication(id).getFirstPublishedAt();
        assertThat(publishingService.publish(owner.getId(), id).published()).isTrue();
        assertAgrees(id, true);

        assertThat(publishingService.unpublish(owner.getId(), id).published()).isFalse();
        assertThat(publishingService.unpublish(owner.getId(), id).published()).isFalse();
        assertAgrees(id, false);

        assertThat(publishingService.publish(owner.getId(), id).published()).isTrue();
        assertAgrees(id, true);
        assertThat(publication(id).getFirstPublishedAt()).isNotNull().isEqualTo(firstStamp);
        assertThat(publishedEvents(id)).isEqualTo(1);
    }

    @Test
    void publish_WhenTakenDownAtOnce_IsWithdrawnOrRefusedAndAnnouncedAtMostOnce() throws Exception {
        List<String> defects = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            UUID id = draft();
            Race race = race(() -> publishingService.publish(owner.getId(), id),
                    () -> moderationService.deletePlanner(moderator.getId(), id, "race"));

            boolean refused = race.first() instanceof PlannerForbiddenException;
            if ((race.first() != null && !refused) || race.second() != null) {
                defects.add(round + ": " + race);
            }
            if (published(id) || catalogued(id) || moderation(id).getTakenDownAt() == null) {
                defects.add(round + ": not withdrawn");
            }
            if (publishedEvents(id) != (refused ? 0 : 1)) {
                defects.add(round + ": " + publishedEvents(id) + " events, refused " + refused);
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void publish_WhenUnpublishedAtOnce_LeavesCatalogAndPublicationAgreeing() throws Exception {
        List<String> defects = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            UUID id = draft();
            Race race = race(() -> publishingService.publish(owner.getId(), id),
                    () -> publishingService.unpublish(owner.getId(), id));

            if (race.failed() || published(id) != catalogued(id) || publishedEvents(id) != 1) {
                defects.add(round + ": " + race + " published " + published(id) + " catalogued " + catalogued(id)
                        + " events " + publishedEvents(id));
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void publish_WhenPublishedTwiceAtOnce_RecordsOneEvent() throws Exception {
        List<String> defects = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            UUID id = draft();
            Race race = race(() -> publishingService.publish(owner.getId(), id),
                    () -> publishingService.publish(owner.getId(), id));

            if (race.failed() || !published(id) || !catalogued(id) || publishedEvents(id) != 1) {
                defects.add(round + ": " + race + " events " + publishedEvents(id));
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void hide_WhenPublishedAtOnce_KeepsBothAndUnhidingAtAnUnpublishKeepsBoth() throws Exception {
        List<String> defects = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            UUID id = draft();
            Race hiding = race(() -> publishingService.publish(owner.getId(), id), () -> hide(id));
            if (hiding.failed() || !published(id) || !catalogued(id) || !moderation(id).isHiddenFromRecommended()) {
                defects.add(round + ": " + hiding + " after hide");
            }

            Race unhiding = race(() -> publishingService.unpublish(owner.getId(), id), () -> unhide(id));
            if (unhiding.failed() || published(id) || catalogued(id) || moderation(id).isHiddenFromRecommended()) {
                defects.add(round + ": " + unhiding + " after unhide");
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void publish_WhenTakenDown_IsRefusedAsForbidden() {
        UUID id = draft();
        moderationService.deletePlanner(moderator.getId(), id, "taken down");

        assertRejected(() -> publishingService.publish(owner.getId(), id)).withCode("PLANNER_FORBIDDEN");

        assertAgrees(id, false);
        assertThat(publishedEvents(id)).isZero();
    }

    @Test
    void takeDown_WhenPublishedUnpublishedAndAlreadyTakenDown_WithdrawsOnceAndKeepsTheFirstStamp() {
        UUID listed = draft();
        publishingService.publish(owner.getId(), listed);
        UUID unlisted = draft();

        for (UUID id : List.of(listed, unlisted)) {
            moderationService.deletePlanner(moderator.getId(), id, "first");
            assertAgrees(id, false);
            Instant stamp = moderation(id).getTakenDownAt();
            assertThat(stamp).isNotNull();

            moderationService.deletePlanner(moderator.getId(), id, "again");
            assertThat(moderation(id).getTakenDownAt()).isEqualTo(stamp);
        }
    }

    @Test
    void hide_WhenItsTransactionReadThePlannerBeforeATakedown_KeepsTheTakedown() {
        UUID id = draft();

        FilterRowsSync.readCommitted(transactionTemplate.getTransactionManager()).executeWithoutResult(status -> {
            assertThat(published(id)).isFalse();
            elsewhere(() -> moderationService.deletePlanner(moderator.getId(), id, "between"));
            hide(id);
        });

        assertThat(moderation(id).getTakenDownAt()).isNotNull();
        assertThat(moderation(id).isHiddenFromRecommended()).isTrue();
    }

    @Test
    void setOwnerNotifications_WhenItsTransactionReadThePlannerBeforeAPublish_KeepsThePublication() {
        UUID id = draft();

        FilterRowsSync.readCommitted(transactionTemplate.getTransactionManager()).executeWithoutResult(status -> {
            assertThat(published(id)).isFalse();
            elsewhere(() -> publishingService.publish(owner.getId(), id));
            publishingService.setOwnerNotifications(owner.getId(), id, NotificationSetting.OFF);
        });

        assertThat(publication(id).getOwnerNotifications()).isEqualTo(NotificationSetting.OFF);
        assertThat(publication(id).getFirstPublishedAt()).isNotNull();
        assertAgrees(id, true);
    }

    @Test
    void subscribe_WhenEightMeet_EndsSubscribedOnOneRow() throws Exception {
        UUID id = publishedPlanner();
        List<String> defects = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            User reader = reader(round);

            List<Throwable> thrown = together(SUBSCRIBES, () -> subscriptionService.subscribe(reader.getId(), id));
            if (!thrown.isEmpty() || !List.of(true).equals(subscriptions(reader, id))) {
                defects.add(round + ": " + thrown + " " + subscriptions(reader, id));
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void subscribe_WhenUnsubscribedAtOnce_EndsInOneOfTheTwoStatesWithoutAnError() throws Exception {
        UUID id = publishedPlanner();
        List<String> defects = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            User reader = reader(round);
            for (String start : List.of("no row", "a row")) {
                Race race = race(() -> subscriptionService.subscribe(reader.getId(), id),
                        () -> subscriptionService.unsubscribe(reader.getId(), id));
                if (race.failed() || subscriptions(reader, id).size() != 1) {
                    defects.add(round + " from " + start + ": " + race + " " + subscriptions(reader, id));
                }
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void publish_WhenTheOwnerOptedOutBeforeARepublish_KeepsTheOptOut() {
        UUID id = draft();
        publishingService.publish(owner.getId(), id);
        subscriptionService.unsubscribe(owner.getId(), id);
        publishingService.unpublish(owner.getId(), id);

        publishingService.publish(owner.getId(), id);

        assertThat(subscriptions(owner, id)).containsExactly(false);
    }

    @Test
    void save_WhenPublishedAtOnce_LeavesTheCatalogAndFilterRowsOnTheCommittedContent() {
        List<String> defects = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            UUID id = draft();
            UpsertPlannerRequest edit = keywordEdit(id, "Raced " + round);
            Race race = race(() -> commandService.upsertPlanner(owner.getId(), DEVICE, id, edit, WriteMode.CHECKED),
                    () -> publishingService.publish(owner.getId(), id));

            StoredPlanner after = plannerRepository.findAggregate(id).orElseThrow();
            if (race.failed() || !published(id) || !after.content().title().equals("Raced " + round)
                    || !searchRowsFollow(id, after)) {
                defects.add(round + ": " + race + " " + catalogRepository.findById(id).map(PlannerCatalog::getTitle)
                        + " " + keywordFilterRows(id));
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void save_WhenDeletedAtOnce_AnswersFirstOrAbsentAndLeavesNoSearchRows() {
        List<String> defects = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            UUID id = publishedPlanner();
            UpsertPlannerRequest edit = keywordEdit(id, "Raced " + round);
            Race race = race(() -> commandService.upsertPlanner(owner.getId(), DEVICE, id, edit, WriteMode.CHECKED),
                    () -> commandService.deletePlanner(owner.getId(), id));

            boolean saveAnswered = race.first() == null || race.first() instanceof PlannerNotFoundException;
            if (!saveAnswered || race.second() != null || !tombstoned(id) || catalogued(id)
                    || !keywordFilterRows(id).isEmpty() || entityFilterRows(id) != 0) {
                defects.add(round + ": " + race + " tombstoned " + tombstoned(id) + " catalogued " + catalogued(id));
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void hide_WhenARepublishThatReadTheListingRacesIt_LeavesThePlannerHiddenAndUnrecommended() throws Exception {
        List<String> defects = new ArrayList<>();
        UUID republishedFirst = republishable(new Listing.Listed());
        Race afterTheRead = held(PUBLICATION_ROW, republishedFirst,
                () -> publishingService.publish(owner.getId(), republishedFirst), () -> hide(republishedFirst));
        UUID hiddenFirst = republishable(new Listing.Listed());
        Race beforeTheRead = held(MODERATION_ROW, hiddenFirst,
                () -> hide(hiddenFirst), () -> publishingService.publish(owner.getId(), hiddenFirst));

        for (Map.Entry<UUID, Race> order : Map.of(republishedFirst, afterTheRead, hiddenFirst, beforeTheRead)
                .entrySet()) {
            UUID id = order.getKey();
            if (order.getValue().failed() || !moderation(id).isHiddenFromRecommended() || !catalogued(id)
                    || recommended(id)) {
                defects.add(id + ": " + order.getValue() + " hidden " + moderation(id).isHiddenFromRecommended()
                        + " catalogued " + catalogued(id) + " recommended " + (catalogued(id) && recommended(id)));
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void unhide_WhenARepublishThatReadTheListingRacesIt_LeavesThePlannerListedAndRecommended() throws Exception {
        List<String> defects = new ArrayList<>();
        UUID republishedFirst = republishable(
                new Listing.Hidden(new Option.Some<>(moderator.getId()), "off-list", Instant.now()));
        Race afterTheRead = held(PUBLICATION_ROW, republishedFirst,
                () -> publishingService.publish(owner.getId(), republishedFirst), () -> unhide(republishedFirst));
        UUID unhiddenFirst = republishable(
                new Listing.Hidden(new Option.Some<>(moderator.getId()), "off-list", Instant.now()));
        Race beforeTheRead = held(MODERATION_ROW, unhiddenFirst,
                () -> unhide(unhiddenFirst), () -> publishingService.publish(owner.getId(), unhiddenFirst));

        for (Map.Entry<UUID, Race> order : Map.of(republishedFirst, afterTheRead, unhiddenFirst, beforeTheRead)
                .entrySet()) {
            UUID id = order.getKey();
            if (order.getValue().failed() || moderation(id).isHiddenFromRecommended() || !catalogued(id)
                    || !recommended(id)) {
                defects.add(id + ": " + order.getValue() + " hidden " + moderation(id).isHiddenFromRecommended()
                        + " catalogued " + catalogued(id) + " recommended " + (catalogued(id) && recommended(id)));
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void castVote_WhenTheCrossingVoteRacesAHide_DeadlocksNeitherAndLeavesTheHiddenPlannerUnrecommended()
            throws Exception {
        List<String> defects = new ArrayList<>();
        for (boolean voteFirst : List.of(true, false)) {
            UUID id = oneVoteBelowRecommended();
            User voter = reader(voteFirst ? 100 : 101);
            Runnable vote = () -> engagementService.castVote(voter.getId(), id, VoteType.UP);
            Runnable hiding = () -> hide(id);
            Race race = voteFirst ? held(CATALOG_ROW, id, vote, hiding) : held(CATALOG_ROW, id, hiding, vote);

            if (race.failed()) {
                defects.add((voteFirst ? "vote first: " : "hide first: ") + race);
                continue;
            }
            awaitRecommendedDispatched(id);
            if (!moderation(id).isHiddenFromRecommended() || recommended(id)) {
                defects.add((voteFirst ? "vote first" : "hide first") + ": recommended after the dispatch");
            }
        }
        assertThat(defects).isEmpty();
    }

    @Test
    void castVote_WhenItCrossesTheThreshold_RecommendsThePlannerOnceTheEffectIsDispatched() {
        UUID id = oneVoteBelowRecommended();

        engagementService.castVote(reader(102).getId(), id, VoteType.UP);

        awaitRecommendedDispatched(id);
        assertThat(recommended(id)).isTrue();
    }

    private UUID republishable(Listing listing) {
        UUID id = draft();
        jdbc.update("UPDATE planner_stats SET upvotes = ? WHERE planner_id = UUID_TO_BIN(?)", recommendedThreshold,
                id.toString());
        publishingService.publish(owner.getId(), id);
        switch (listing) {
            case Listing.Listed listed -> { }
            case Listing.Hidden hidden -> hide(id);
        }
        publishingService.unpublish(owner.getId(), id);
        return id;
    }

    private UUID oneVoteBelowRecommended() {
        UUID id = draft();
        jdbc.update("UPDATE planner_stats SET upvotes = ? WHERE planner_id = UUID_TO_BIN(?)", recommendedThreshold - 1,
                id.toString());
        publishingService.publish(owner.getId(), id);
        return id;
    }

    private void awaitRecommendedDispatched(UUID id) {
        Hang.until(() -> Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT COUNT(*) = 1 FROM domain_events WHERE aggregate_id = UUID_TO_BIN(?) AND event_type = ?"
                        + " AND dispatched_at IS NOT NULL",
                Boolean.class, id.toString(), DomainEventType.PLANNER_RECOMMENDED.name())),
                "the recommended event's dispatch");
    }

    private boolean recommended(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT recommended FROM planner_catalog WHERE planner_id = UUID_TO_BIN(?)", Boolean.class,
                id.toString()));
    }

    private Race held(String holderLock, UUID id, Runnable first, Runnable second) throws Exception {
        CompletableFuture<Void> one;
        CompletableFuture<Void> two;
        try (Connection holder = jdbc.getDataSource().getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(holderLock)) {
                lock.setString(1, id.toString());
                lock.executeQuery().close();
            }
            one = LockWaits.waiting(LockWaits.holding(holder), () -> {
                first.run();
                return null;
            }, "the first transaction queueing on the holder's lock");
            two = LockWaits.waiting(LockWaits.holding(holder), () -> {
                second.run();
                return null;
            }, "the second transaction queueing behind the first");
            holder.commit();
        }
        return new Race(failureOf(one), failureOf(two));
    }

    private static Throwable failureOf(CompletableFuture<Void> racer) {
        try {
            Hang.get(racer, "a racer after the holder commits");
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }

    private UpsertPlannerRequest keywordEdit(UUID id, String title) {
        StoredPlanner stored = plannerRepository.findAggregate(id).orElseThrow();
        return UpsertRequests.resending(stored)
                .title(title)
                .content(TestDataFactory.withSelectedKeywords(stored.content().json(), Set.of("Burst")))
                .syncVersion(stored.content().syncVersion())
                .build();
    }

    private boolean searchRowsFollow(UUID id, StoredPlanner committed) {
        Set<String> keywords = committed.content().keywords().stream()
                .map(PlannerKeywords::filterKeyword)
                .collect(Collectors.toSet());
        return catalogRepository.findById(id)
                .filter(row -> row.getTitle().equals(committed.content().title()))
                .filter(row -> row.keywordsOrEmpty().equals(committed.content().keywords()))
                .isPresent()
                && keywordFilterRows(id).equals(keywords);
    }

    private Set<String> keywordFilterRows(UUID id) {
        return Set.copyOf(jdbc.queryForList(
                "SELECT keyword FROM planner_keyword_filter WHERE planner_id = UUID_TO_BIN(?)",
                String.class, id.toString()));
    }

    private int entityFilterRows(UUID id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM planner_entity_filter WHERE planner_id = UUID_TO_BIN(?)",
                Integer.class, id.toString());
    }

    private boolean tombstoned(UUID id) {
        return jdbc.queryForObject(
                "SELECT deleted_at IS NOT NULL FROM planner_content WHERE planner_id = UUID_TO_BIN(?)",
                Boolean.class, id.toString());
    }

    private record Race(Throwable first, Throwable second) {

        boolean failed() {
            return first != null || second != null;
        }
    }

    private static Race race(Runnable first, Runnable second) {
        CyclicBarrier start = new CyclicBarrier(2);
        AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        AtomicReference<Throwable> secondFailure = new AtomicReference<>();
        Thread one = started(first, start, firstFailure);
        Thread two = started(second, start, secondFailure);
        Hang.ended(one, "the first racer");
        Hang.ended(two, "the second racer");
        return new Race(firstFailure.get(), secondFailure.get());
    }

    private static List<Throwable> together(int parties, Runnable body) {
        CyclicBarrier start = new CyclicBarrier(parties);
        List<AtomicReference<Throwable>> failures = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (int party = 0; party < parties; party++) {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            failures.add(failure);
            threads.add(started(body, start, failure));
        }
        threads.forEach(thread -> Hang.ended(thread, "a racer"));
        return failures.stream().map(AtomicReference::get).filter(Objects::nonNull).toList();
    }

    private static Thread started(Runnable body, CyclicBarrier start, AtomicReference<Throwable> failure) {
        Thread thread = new Thread(() -> {
            try {
                Hang.await(start, "both racers reaching the barrier");
                body.run();
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void elsewhere(Runnable body) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Hang.ended(started(body, new CyclicBarrier(1), failure), "the concurrent write");
        assertThat(failure.get()).isNull();
    }

    private void hide(UUID id) {
        moderationService.hideFromRecommended(id, moderator.getId(), new HidePlannerRequest("off-list"));
    }

    private void unhide(UUID id) {
        moderationService.unhideFromRecommended(id, moderator.getId());
    }

    private User reader(int round) {
        return TestDataFactory.createTestUser(userRepository, "state-race-reader" + round + "@example.com");
    }

    private UUID draft() {
        UUID id = TestDataFactory.createTestPlanner(plannerSeeds, owner, false).id();
        plannerSeeds.persist(PlannerStats.builder().plannerId(id).build());
        return id;
    }

    private UUID publishedPlanner() {
        UUID id = draft();
        publishingService.publish(owner.getId(), id);
        return id;
    }

    private PlannerPublication publication(UUID id) {
        return publicationRepository.findById(id).orElseThrow();
    }

    private PlannerModeration moderation(UUID id) {
        return moderationRepository.findById(id).orElseThrow();
    }

    private boolean published(UUID id) {
        return publication(id).isPublished();
    }

    private boolean catalogued(UUID id) {
        return catalogRepository.existsById(id);
    }

    private void assertAgrees(UUID id, boolean visible) {
        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(published(id)).as("published").isEqualTo(visible);
            softly.assertThat(catalogued(id)).as("catalog row").isEqualTo(visible);
        });
    }

    private int publishedEvents(UUID id) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM domain_events WHERE aggregate_id = UUID_TO_BIN(?) AND event_type = ?",
                Integer.class, id.toString(), DomainEventType.PLANNER_PUBLISHED.name());
    }

    private List<Boolean> subscriptions(User user, UUID id) {
        return jdbc.queryForList(
                "SELECT enabled FROM planner_subscriptions WHERE user_id = ? AND planner_id = UUID_TO_BIN(?)",
                Boolean.class, user.getId(), id.toString());
    }
}
