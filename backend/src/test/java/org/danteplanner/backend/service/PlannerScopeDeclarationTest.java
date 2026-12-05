package org.danteplanner.backend.service;

import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.planner.repository.LockedPlanners;
import org.danteplanner.backend.planner.repository.PlannerLockOutcome;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import java.util.Comparator;

import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.planner.repository.PlannerContentRepository;
import org.danteplanner.backend.planner.api.Visibility;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.test.util.ReflectionTestUtils;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.danteplanner.backend.planner.service.ModeratorAction;
import org.danteplanner.backend.planner.repository.PlannerModerationRepository;
import org.danteplanner.backend.planner.repository.PlannerPublicationRepository;
import org.danteplanner.backend.moderation.repository.PlannerReportRepository;
import org.danteplanner.backend.moderation.service.PlannerReportService;
import org.danteplanner.backend.moderation.service.RestrictionCheckService;
import org.danteplanner.backend.moderation.validation.ReportUniquenessValidator;
import org.danteplanner.backend.planner.api.PlannerThread;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.VoteType;
import org.danteplanner.backend.planner.gamedata.GameDataLoader;
import org.danteplanner.backend.planner.gamedata.GameDataRegistry;
import org.danteplanner.backend.planner.precondition.ContentVersionValidator;
import org.danteplanner.backend.planner.precondition.PlannerCategoryValidator;
import org.danteplanner.backend.planner.precondition.PlannerLimitValidator;
import org.danteplanner.backend.planner.precondition.PlannerOwnershipValidator;
import org.danteplanner.backend.planner.precondition.PlannerPublishValidator;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerKeywordFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.repository.PlannerSubscriptionRepository;
import org.danteplanner.backend.planner.repository.PlannerVoteRepository;
import org.danteplanner.backend.planner.repository.PublishedPlannerRow;
import org.danteplanner.backend.planner.service.PlannerAccessGuard;
import org.danteplanner.backend.planner.service.PlannerCatalogService;
import org.danteplanner.backend.planner.service.PlannerCommandService;
import org.danteplanner.backend.planner.service.PlannerEngagementService;
import org.danteplanner.backend.planner.service.PlannerModerationTargetAdapter;
import org.danteplanner.backend.planner.service.PlannerPublishingService;
import org.danteplanner.backend.planner.service.PlannerStatsService;
import org.danteplanner.backend.planner.service.PlannerSubscriptionService;
import org.danteplanner.backend.planner.sync.SyncVersionValidator;
import org.danteplanner.backend.planner.validation.PlannerContentValidator;
import org.danteplanner.backend.planner.validation.floor.FloorRules;
import org.danteplanner.backend.planner.validation.sinner.SinnerIdValidator;
import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.repository.DomainEventRepository;
import org.danteplanner.backend.shared.outbox.service.DomainEventRecorder;
import org.danteplanner.backend.support.OwnershipRows;
import org.danteplanner.backend.support.FakeAccountLocks;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.support.UpsertRequests;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.planner.sync.SyncVersionValidator.WriteMode;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, ProofScope.class})
class PlannerScopeDeclarationTest {

    private static final long OWNER_ID = 7L;
    private static final long READER_ID = 8L;
    private static final int MAX_PLANNERS = 100;
    private static final int SCHEMA_VERSION = 2;
    private static final int RECOMMENDED_THRESHOLD = 10;

    @Mock
    private PlannerRepository plannerRepository;


    @Mock

    private PlannerContentRepository contentRepository;

    @Mock
    private PlannerEntityFilterRepository entityFilterRepository;

    @Mock
    private PlannerKeywordFilterRepository keywordFilterRepository;
    @Mock
    private PlannerStatsRepository statsRepository;
    @Mock
    private PlannerCatalogRepository catalogRepository;
    @Mock
    private PlannerPublicationRepository publicationRepository;
    @Mock
    private PlannerModerationRepository moderationRepository;
    @Mock
    private PlannerSubscriptionRepository subscriptionRepository;
    @Mock
    private PlannerVoteRepository voteRepository;
    @Mock
    private PlannerReportRepository reportRepository;
    @Mock
    private DomainEventRepository domainEventRepository;

    @TempDir
    private Path dataDir;

    private final ObjectMapper mapper = new ObjectMapper();
    private final FakeUsers users = new FakeUsers();
    private User owner;

    @BeforeEach
    void setUp() {
        owner = users.add(TestDataFactory.unsavedUser(OWNER_ID));
        users.add(TestDataFactory.user().id(READER_ID).build());
        lenient().when(domainEventRepository.insert(any(DomainEvent.class))).thenAnswer(invocation -> {
            DomainEvent row = invocation.getArgument(0);
            ReflectionTestUtils.setField(row, "id", 1L);
            return row;
        });
        lenient().when(contentRepository.replaceAtVersion(any(), anyLong(), any())).thenReturn(1);
        lenient().when(contentRepository.migrateContent(any(), anyLong(), any(), any())).thenReturn(1);
        lenient().when(contentRepository.markDeleted(any(), any())).thenReturn(1);
        lenient().when(publicationRepository.publishFirst(any(), any(), any())).thenReturn(1);
        lenient().when(contentRepository.replacePublishedAtVersion(any(), any(), anyLong(), any())).thenReturn(1);
        lenient().when(plannerRepository.lock(any())).thenAnswer(
                invocation -> new PlannerLockOutcome.Locked(Proofs.lockedPlanner(invocation.getArgument(0))));
        lenient().when(plannerRepository.lockClaimed(any(), any())).thenAnswer(
                invocation -> new PlannerLockOutcome.Locked(Proofs.lockedPlanner(invocation.getArgument(1))));
        lenient().when(plannerRepository.claim(any(), any(), any(), any())).thenReturn(1);
        lenient().when(publicationRepository.unpublish(any())).thenReturn(1);
        lenient().when(publicationRepository.setOwnerNotifications(any(), any())).thenReturn(1);
        lenient().when(moderationRepository.takeDown(any(), any())).thenReturn(1);
        lenient().when(moderationRepository.hide(any(), any(), any(), any())).thenReturn(1);
        FreshnessDeclarations.begin();
    }

    @AfterEach
    void tearDown() {
        FreshnessDeclarations.clear();
    }

    private PlannerAccessGuard accessGuard() {
        return new PlannerAccessGuard(plannerRepository);
    }

    private RestrictionCheckService restrictionCheck() {
        return new RestrictionCheckService(Clock.systemUTC());
    }

    private StaffMember moderator() {
        return StaffMember.parse(new FakeAccountLocks(users).hold(READER_ID), UserRole.NORMAL, Instant.now())
                .orElseThrow(refusal -> new IllegalStateException("not staff: " + refusal));
    }

    private DomainEventRecorder recorder() {
        return new DomainEventRecorder(domainEventRepository, mapper, event -> { });
    }

    private PlannerCatalogService catalogService() {
        return new PlannerCatalogService(catalogRepository, plannerRepository, statsRepository,
                entityFilterRepository, keywordFilterRepository, null, mapper,
                RECOMMENDED_THRESHOLD);
    }

    private PlannerCommandService commandService(PlannerContentValidator contentValidator) {
        return new PlannerCommandService(plannerRepository, contentRepository, new FakeAccountLocks(users), publicationRepository,
                contentValidator,
                new ContentVersionValidator(TestDataFactory.gameDataRegistry()), catalogService(), accessGuard(),
                new RestrictionCheckService(Clock.systemUTC()), new PlannerCategoryValidator(),
                new PlannerLimitValidator(), new PlannerOwnershipValidator(), new SyncVersionValidator(), mapper, Clock.systemUTC(),
                MAX_PLANNERS, SCHEMA_VERSION);
    }

    private PlannerPublishingService publishingService(PlannerContentValidator contentValidator) {
        PlannerAccessGuard accessGuard = accessGuard();
        return new PlannerPublishingService(plannerRepository, restrictionCheck(), statsRepository, publicationRepository,
                moderationRepository, commandService(contentValidator), contentValidator, catalogService(),
                new PlannerSubscriptionService(subscriptionRepository, accessGuard, new FakeAccountLocks(users), restrictionCheck(),
                        Clock.systemUTC()),
                accessGuard, new FakeAccountLocks(users), new PlannerOwnershipValidator(), new PlannerPublishValidator(),
                new PlannerCategoryValidator(), recorder(), Clock.fixed(Instant.parse("2026-11-23T00:00:00Z"), ZoneOffset.UTC));
    }

    private PlannerContentValidator validatorRenaming(String idMigrations) throws IOException {
        try (var entries = Files.list(Path.of("../static/data"))) {
            for (Path entry : entries.toList()) {
                Files.createSymbolicLink(dataDir.resolve(entry.getFileName()), entry.toAbsolutePath());
            }
        }
        Files.writeString(dataDir.resolve(GameDataRegistry.ID_MIGRATIONS_FILE), idMigrations);
        GameDataRegistry registry = new GameDataRegistry(new GameDataLoader(mapper), dataDir.toString());
        registry.init();
        return new PlannerContentValidator(mapper, 51200, 1024, registry, new SinnerIdValidator(),
                new FloorRules(registry));
    }

    private StoredPlanner planner(boolean published) {
        return TestDataFactory.planner(owner).published(published).build();
    }

    private StoredPlanner stored(StoredPlanner planner) {
        when(plannerRepository.findAggregate(planner.id())).thenReturn(Optional.of(planner));
        lenient().when(plannerRepository.findOwnershipById(planner.id()))
                .thenReturn(Optional.of(OwnershipRows.of(planner)));
        return planner;
    }

    @Test
    void upsertPlanner_WhenThePlannerIsNew_DeclaresItsPlannerAndItsOwner() {
        UUID id = UUID.randomUUID();

        commandService(TestDataFactory.contentValidator())
                .upsertPlanner(OWNER_ID, UUID.randomUUID(), id, UpsertRequests.draft().build(), WriteMode.CHECKED);

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactlyInAnyOrder(
                new FreshnessScope.Planner(id), new FreshnessScope.User(OWNER_ID));
    }

    @Test
    void upsertPlanner_WhenAPublishedPlannerChanges_DeclaresItsPlannerItsOwnerAndGlobal() {
        StoredPlanner planner = planner(true);

        edit(planner);

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactlyInAnyOrder(
                new FreshnessScope.Planner(planner.id()), new FreshnessScope.User(OWNER_ID),
                new FreshnessScope.Global());
    }

    @Test
    void upsertPlanner_WhenADraftChanges_DeclaresItsPlannerAndItsOwnerOnly() {
        StoredPlanner planner = planner(false);

        edit(planner);

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactlyInAnyOrder(
                new FreshnessScope.Planner(planner.id()), new FreshnessScope.User(OWNER_ID));
    }

    private void edit(StoredPlanner planner) {
        when(plannerRepository.findAggregateForOwner(planner.id(), OWNER_ID)).thenReturn(Optional.of(planner));
        lenient().when(plannerRepository.findOwnershipById(planner.id()))
                .thenReturn(Optional.of(OwnershipRows.of(planner)));

        commandService(TestDataFactory.contentValidator()).upsertPlanner(OWNER_ID, UUID.randomUUID(), planner.id(),
                UpsertRequests.draft().id(planner.id().toString()).title("edited-" + UUID.randomUUID()).build(),
                WriteMode.FORCED);
    }

    @Test
    void deletePlanner_WhenItSucceeds_DeclaresItsPlannerItsOwnerAndGlobal() {
        StoredPlanner planner = planner(true);
        when(plannerRepository.findAggregateForOwner(planner.id(), OWNER_ID)).thenReturn(Optional.of(planner));
        lenient().when(plannerRepository.findOwnershipById(planner.id()))
                .thenReturn(Optional.of(OwnershipRows.of(planner)));

        commandService(TestDataFactory.contentValidator()).deletePlanner(OWNER_ID, planner.id());

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactlyInAnyOrder(
                new FreshnessScope.Planner(planner.id()), new FreshnessScope.User(OWNER_ID),
                new FreshnessScope.Global());
    }

    @Test
    void publish_WhenTheStoredContentMigrates_DeclaresItsPlannerItsOwnerAndGlobal() throws IOException {
        PlannerContentValidator renaming = validatorRenaming("{\"egoGift\":{\"rename\":{\"9247\":\"9002\"}}}");
        StoredPlanner planner = stored(TestDataFactory.planner(owner).published(false)
                .content(TestDataFactory.VALID_CONTENT.replace(
                        "\"observationGiftIds\":[]", "\"observationGiftIds\":[\"19247\"]"))
                .build());

        publishingService(renaming).publish(OWNER_ID, planner.id());

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactlyInAnyOrder(
                new FreshnessScope.Planner(planner.id()), new FreshnessScope.User(OWNER_ID),
                new FreshnessScope.Global());
    }

    @Test
    void publish_WhenTheContentNeedsNoMigration_DeclaresItsPlannerAndGlobal() {
        StoredPlanner planner = stored(planner(false));

        publishingService(TestDataFactory.contentValidator()).publish(OWNER_ID, planner.id());

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactlyInAnyOrder(
                new FreshnessScope.Planner(planner.id()), new FreshnessScope.Global());
    }

    @Test
    void unpublish_WhenThePlannerWasPublished_DeclaresItsPlannerAndGlobal() {
        StoredPlanner planner = stored(planner(true));

        publishingService(TestDataFactory.contentValidator()).unpublish(OWNER_ID, planner.id());

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactlyInAnyOrder(
                new FreshnessScope.Planner(planner.id()), new FreshnessScope.Global());
    }

    @Test
    void withdrawFromPublicView_WhenItTakesThePlannerDown_DeclaresItsPlannerAndGlobal() {
        StoredPlanner planner = stored(planner(true));

        publishingService(TestDataFactory.contentValidator()).withdrawFromPublicView(moderator(), planner.id(),
                new ModeratorAction.TakeDown());

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactlyInAnyOrder(
                new FreshnessScope.Planner(planner.id()), new FreshnessScope.Global());
    }

    @Test
    void changeRecommendedListing_WhenItHidesThePlanner_DeclaresGlobalOnly() {
        StoredPlanner planner = stored(planner(true));

        publishingService(TestDataFactory.contentValidator()).changeRecommendedListing(moderator(), planner.id(),
                new ModeratorAction.Hide("freshness"));

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactly(new FreshnessScope.Global());
    }

    @Test
    void setOwnerNotifications_WhenTheOwnerSetsThem_DeclaresItsPlannerOnly() {
        StoredPlanner planner = stored(planner(true));

        publishingService(TestDataFactory.contentValidator()).setOwnerNotifications(OWNER_ID, planner.id(),
                NotificationSetting.OFF);

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactly(new FreshnessScope.Planner(planner.id()));
    }

    @Test
    void castVote_WhenItIsTheFirstVote_DeclaresItsPlannerAndGlobal() {
        StoredPlanner planner = planner(true);
        when(plannerRepository.findAggregateWithAuthor(planner.id()))
                .thenReturn(Optional.of(new PublishedPlannerRow(planner, TestDataFactory.profileOf(owner), Visibility.SHOWN)));
        PlannerAccessGuard accessGuard = accessGuard();
        PlannerEngagementService engagement = new PlannerEngagementService(voteRepository,
                new PlannerStatsService(statsRepository), new FakeAccountLocks(users), restrictionCheck(), recorder(),
                accessGuard,
                new PlannerReportService(reportRepository, new PlannerModerationTargetAdapter(null, accessGuard),
                        new ReportUniquenessValidator(), new FakeAccountLocks(users), restrictionCheck()),
                Clock.systemUTC(), RECOMMENDED_THRESHOLD);
        when(voteRepository.insertIgnore(any(), any(), any(), any())).thenReturn(1);

        engagement.castVote(READER_ID, planner.id(), VoteType.UP);

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactlyInAnyOrder(
                new FreshnessScope.Planner(planner.id()), new FreshnessScope.Global());
    }

    @Test
    void accountDeactivated_WhenTheOwnerHasPublishedPlanners_DeclaresGlobalOnly() {
        List<UUID> published = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(plannerRepository.findPublishedIdsOwnedBy(OWNER_ID)).thenReturn(published);
        when(plannerRepository.lockAllOwnedBy(any(OwnedAccount.class))).thenAnswer(invocation -> locked(published));

        catalogService().accountDeactivated(Proofs.ownedAccount(OWNER_ID, UserRole.NORMAL));

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactly(new FreshnessScope.Global());
    }

    @Test
    void accountReactivated_WhenTheOwnerHasPublishedPlanners_DeclaresGlobalOnly() {
        List<UUID> published = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(plannerRepository.findPublishedIdsOwnedBy(OWNER_ID)).thenReturn(published);
        when(plannerRepository.lockAllOwnedBy(any(DeactivatedAccount.class))).thenAnswer(invocation -> locked(published));

        catalogService().accountReactivated(Proofs.deactivatedAccount(OWNER_ID, Instant.parse("2027-01-01T00:00:00Z")));

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactly(new FreshnessScope.Global());
    }

    @Test
    void subscribe_WhenCalled_DeclaresItsPlannerOnly() {
        UUID plannerId = publishedThread();

        subscriptionService().subscribe(READER_ID, plannerId);

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactly(new FreshnessScope.Planner(plannerId));
    }

    @Test
    void unsubscribe_WhenCalled_DeclaresItsPlannerOnly() {
        UUID plannerId = UUID.randomUUID();

        subscriptionService().unsubscribe(READER_ID, plannerId);

        assertThat(FreshnessDeclarations.declaration().scopes()).containsExactly(new FreshnessScope.Planner(plannerId));
    }

    private static <L> LockedPlanners<L> locked(List<UUID> ids) {
        return Proofs.lockedPlanners(OWNER_ID, ids.stream()
                .sorted(Comparator.comparing(UUID::getMostSignificantBits, Long::compareUnsigned)
                        .thenComparing(UUID::getLeastSignificantBits, Long::compareUnsigned))
                .toList());
    }

    private UUID publishedThread() {
        UUID plannerId = UUID.randomUUID();
        when(plannerRepository.findThread(plannerId))
                .thenReturn(Optional.of(new PlannerThread(plannerId, OWNER_ID, Visibility.SHOWN)));
        return plannerId;
    }

    private PlannerSubscriptionService subscriptionService() {
        return new PlannerSubscriptionService(subscriptionRepository, accessGuard(), new FakeAccountLocks(users),
                restrictionCheck(), Clock.systemUTC());
    }
}
