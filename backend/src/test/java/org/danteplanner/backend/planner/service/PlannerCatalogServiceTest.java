package org.danteplanner.backend.planner.service;

import org.danteplanner.backend.shared.lock.LockOrder;

import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.LockedPlanners;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.planner.repository.ContentWrite;
import org.danteplanner.backend.planner.repository.StoredPlanner.StoredContent;
import java.time.Instant;
import org.danteplanner.backend.planner.precondition.PlannerPublishValidator;
import tools.jackson.databind.ObjectMapper;
import org.danteplanner.backend.planner.entity.Publication;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerCatalog;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.planner.gamedata.FloorRuleTable;
import org.danteplanner.backend.planner.gamedata.GameDataLoader;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository.FloorScopeRow;
import org.danteplanner.backend.planner.repository.PlannerKeywordFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.validation.floor.FloorRules;
import org.danteplanner.backend.support.MockCalls;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, ProofScope.class})
class PlannerCatalogServiceTest {

    private static final Instant PURGE_AT = Instant.parse("2027-01-01T00:00:00Z");


    private static final FloorRuleTable TABLE = new GameDataLoader(new ObjectMapper())
            .loadFloorRules(Path.of("../static/data/plannerFloorRules.json"));

    private static final int THRESHOLD = 5;
    private static final Long OWNER_ID = 7L;

    @Mock
    private PlannerCatalogRepository catalogRepository;

    @Mock
    private PlannerRepository plannerRepository;

    @Mock
    private PlannerStatsRepository statsRepository;

    @Mock
    private PlannerEntityFilterRepository entityFilterRepository;

    @Mock
    private PlannerKeywordFilterRepository keywordFilterRepository;

    private PlannerCatalogService catalogService;

    @BeforeEach
    void setUp() {
        catalogService = new PlannerCatalogService(catalogRepository, plannerRepository, statsRepository,
                entityFilterRepository, keywordFilterRepository, new FloorRules(TestDataFactory.gameDataRegistry()),
                new ObjectMapper(), THRESHOLD);
    }

    @Test
    void onBecameVisible_WhenCalled_AddsTheRowAndSyncsTheFilters() {
        StoredPlanner planner = loadedPlanner();

        catalogService.onBecameVisible(Proofs.lockedPlanner(planner.id()), planner,
                        new PlannerPublishValidator().requirePublishable(planner), (Publication.Published) planner.publication());

        verify(catalogRepository).insert(any(), any(PlannerCatalog.class));
        verifySynced(planner.id());
    }

    @Test
    void onBecameInvisible_WhenCalled_RemovesTheRowAndClearsTheFilters() {
        UUID plannerId = UUID.randomUUID();

        catalogService.onBecameInvisible(Proofs.lockedPlanner(plannerId));

        verify(catalogRepository).deleteByPlannerId(lockOf(plannerId));
        verifyCleared(plannerId);
    }

    @Test
    void accountDeactivated_WhenCalled_WithdrawsAndClearsEachPlannersFilters() {
        List<UUID> published = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(plannerRepository.findPublishedIdsOwnedBy(OWNER_ID)).thenReturn(published);
        when(plannerRepository.lockAllOwnedBy(any(OwnedAccount.class))).thenAnswer(invocation -> locked(published));

        catalogService.accountDeactivated(Proofs.ownedAccount(OWNER_ID, UserRole.NORMAL));

        verify(catalogRepository).withdrawAllOwnedBy(any());
        published.forEach(this::verifyCleared);
    }

    @Test
    void accountReactivated_WhenCalled_RestoresAndRebuildsEachPlanner() {
        List<UUID> published = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(plannerRepository.findPublishedIdsOwnedBy(OWNER_ID)).thenReturn(published);
        published.forEach(id -> when(plannerRepository.existsPublishedById(id)).thenReturn(true));
        when(plannerRepository.lockAllOwnedBy(any(DeactivatedAccount.class))).thenAnswer(invocation -> locked(published));

        catalogService.accountReactivated(Proofs.deactivatedAccount(OWNER_ID, PURGE_AT));

        verify(catalogRepository).restoreAllOwnedBy(any(), eq(THRESHOLD));
        published.forEach(id -> verify(entityFilterRepository).rebuildPlannerFilters(lockOf(id), eq(0)));
    }

    @Test
    void accountDeactivated_WhenCalled_LocksTheOwnersContentRowsBeforeAnyPlannerStatement() {
        when(plannerRepository.lockAllOwnedBy(any(OwnedAccount.class))).thenAnswer(invocation -> locked(List.of()));

        catalogService.accountDeactivated(Proofs.ownedAccount(OWNER_ID, UserRole.NORMAL));

        assertThat(MockCalls.inOrder(plannerRepository, catalogRepository, statsRepository,
                entityFilterRepository, keywordFilterRepository)).startsWith("lockAllOwnedBy");
    }

    @Test
    void accountReactivated_WhenCalled_LocksTheOwnersContentRowsBeforeAnyPlannerStatement() {
        when(plannerRepository.lockAllOwnedBy(any(DeactivatedAccount.class))).thenAnswer(invocation -> locked(List.of()));

        catalogService.accountReactivated(Proofs.deactivatedAccount(OWNER_ID, PURGE_AT));

        assertThat(MockCalls.inOrder(plannerRepository, catalogRepository, statsRepository,
                entityFilterRepository, keywordFilterRepository)).startsWith("lockAllOwnedBy");
    }

    @Test
    void refreshRecommended_WhenCalled_PassesTheThreshold() {
        UUID plannerId = UUID.randomUUID();

        catalogService.refreshRecommended(Proofs.lockedPlanner(plannerId));

        verify(catalogRepository).refreshRecommended(lockOf(plannerId), eq(THRESHOLD));
    }

    @Test
    void onVisibleEditCommitted_WhenCompositionUnchanged_CopiesScalarsWithoutSyncingFilters() {
        StoredPlanner before = loadedPlanner();
        StoredContent stored = before.content();
        StoredPlanner after = saved(before, "Renamed", stored.category(), stored.keywords(), stored.json());

        catalogService.onVisibleEditCommitted(Proofs.lockedPlanner(before.id()), before, after);

        verify(catalogRepository).copyScalars(lockOf(before.id()), eq("Renamed"), eq(stored.category()), eq(stored.keywords()));
        verifyNotSynced();
        assertThat(TransactionSynchronizationManager.getSynchronizations())
                .filteredOn(synchronization -> !(synchronization instanceof LockOrder.Binding)).isEmpty();
    }

    @Test
    void onVisibleEditCommitted_WhenContentChanged_SyncsTheFilters() {
        StoredPlanner before = loadedPlanner();
        StoredContent stored = before.content();

        assertFiltersSynced(before, saved(before, stored.title(), stored.category(), stored.keywords(),
                "{\"selectedGiftIds\":[\"9099\"]}"));
    }

    @Test
    void onVisibleEditCommitted_WhenKeywordsChanged_SyncsTheFilters() {
        StoredPlanner before = loadedPlanner();
        StoredContent stored = before.content();

        assertFiltersSynced(before, saved(before, stored.title(), stored.category(), Set.of("Burst"), stored.json()));
    }

    @Test
    void onVisibleEditCommitted_WhenCategoryChanged_SyncsTheFilters() {
        StoredPlanner before = loadedPlanner();
        StoredContent stored = before.content();

        assertFiltersSynced(before, saved(before, stored.title(), "10F", stored.keywords(), stored.json()));
    }

    @Test
    void onVisibleEditCommitted_WhenContentIsTheSameDocumentReformatted_SyncsNothing() {
        StoredPlanner before = loadedPlanner();
        StoredContent stored = before.content();

        catalogService.onVisibleEditCommitted(Proofs.lockedPlanner(before.id()), before, saved(before, stored.title(), stored.category(),
                stored.keywords(), " " + stored.json().replace(",", " , ") + " "));

        verifyNotSynced();
    }

    @Test
    void onVisibleEditCommitted_WhenContentIsUnparseable_SyncsTheFilters() {
        StoredPlanner before = loadedPlanner();
        StoredContent stored = before.content();

        assertFiltersSynced(before, saved(before, stored.title(), stored.category(), stored.keywords(), "{not json"));
    }

    @Test
    void syncFilterRows_WhenThePlannerIsVisible_RebuildsWithoutClearing() {
        UUID plannerId = UUID.randomUUID();
        when(plannerRepository.existsPublishedById(plannerId)).thenReturn(true);
        stubScope(plannerId, PlannerType.REFRACTED_RAILWAY, "RR_PLACEHOLDER");

        catalogService.syncFilterRows(Proofs.lockedPlanner(plannerId));

        verify(entityFilterRepository).rebuildPlannerFilters(lockOf(plannerId), eq(0));
        verify(entityFilterRepository, never()).deleteByPlannerId(any());
        verify(keywordFilterRepository, never()).deleteByPlannerId(any());
    }

    @Test
    void syncFilterRows_WhenThePlannerIsNotVisible_ClearsBothFilterTablesWithoutRebuilding() {
        UUID plannerId = UUID.randomUUID();

        catalogService.syncFilterRows(Proofs.lockedPlanner(plannerId));

        verifyCleared(plannerId);
        verify(entityFilterRepository, never()).rebuildPlannerFilters(any(), anyInt());
    }

    @Test
    void syncFilterRows_WhenThePlannerIsNotVisible_ReadsItsScopeBeforeClearing() {
        UUID plannerId = UUID.randomUUID();

        catalogService.syncFilterRows(Proofs.lockedPlanner(plannerId));

        InOrder order = inOrder(entityFilterRepository, plannerRepository);
        order.verify(entityFilterRepository).floorScopeOf(plannerId);
        order.verify(plannerRepository).existsPublishedById(plannerId);
        order.verify(entityFilterRepository).deleteByPlannerId(lockOf(plannerId));
    }

    @Test
    void syncFilterRows_WhenMirrorDungeonPlanner_PassesTheTableFloorCount() {
        UUID plannerId = UUID.randomUUID();
        when(plannerRepository.existsPublishedById(plannerId)).thenReturn(true);
        stubScope(plannerId, PlannerType.MIRROR_DUNGEON, "10F");

        catalogService.syncFilterRows(Proofs.lockedPlanner(plannerId));

        verify(entityFilterRepository).rebuildPlannerFilters(lockOf(plannerId), eq(TABLE.floorCount(MDCategory.F10)));
    }

    @Test
    void syncFilterRows_WhenPlannerHasNoContent_PassesZeroFloors() {
        UUID plannerId = UUID.randomUUID();
        when(plannerRepository.existsPublishedById(plannerId)).thenReturn(true);
        when(entityFilterRepository.floorScopeOf(plannerId)).thenReturn(Optional.empty());

        catalogService.syncFilterRows(Proofs.lockedPlanner(plannerId));

        verify(entityFilterRepository).rebuildPlannerFilters(lockOf(plannerId), eq(0));
    }

    @Test
    void syncFilterRows_WhenMirrorDungeonCategoryIsUnknown_ThrowsBeforeTheRebuild() {
        UUID plannerId = UUID.randomUUID();
        when(plannerRepository.existsPublishedById(plannerId)).thenReturn(true);
        stubScope(plannerId, PlannerType.MIRROR_DUNGEON, "20F");

        assertThatThrownBy(() -> catalogService.syncFilterRows(Proofs.lockedPlanner(plannerId)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown MDCategory value: 20F");

        verify(entityFilterRepository, never()).rebuildPlannerFilters(any(), anyInt());
    }

    @Test
    void floorScopeOf_WhenDeclared_ReadsTheContentRowWithoutALock() throws NoSuchMethodException {
        Query query = PlannerEntityFilterRepository.class.getMethod("floorScopeOf", UUID.class)
                .getAnnotation(Query.class);

        assertThat(query.nativeQuery()).isTrue();
        assertThat(query.value()).doesNotContainIgnoringCase("FOR UPDATE");
    }

    private void assertFiltersSynced(StoredPlanner before, StoredPlanner after) {
        catalogService.onVisibleEditCommitted(Proofs.lockedPlanner(before.id()), before, after);

        verifySynced(before.id());
        assertThat(TransactionSynchronizationManager.getSynchronizations())
                .filteredOn(synchronization -> !(synchronization instanceof LockOrder.Binding)).isEmpty();
    }

    private static LockedPlanner lockOf(UUID plannerId) {
        return argThat(planner -> planner.id().equals(plannerId));
    }

    private static <L> LockedPlanners<L> locked(List<UUID> ids) {
        return Proofs.lockedPlanners(OWNER_ID, ids.stream()
                .sorted(Comparator.comparing(UUID::getMostSignificantBits, Long::compareUnsigned)
                        .thenComparing(UUID::getLeastSignificantBits, Long::compareUnsigned))
                .toList());
    }

    private void stubScope(UUID plannerId, PlannerType plannerType, String category) {
        FloorScopeRow scope = new FloorScopeRow() {
            @Override
            public PlannerType getPlannerType() {
                return plannerType;
            }

            @Override
            public String getCategory() {
                return category;
            }
        };
        when(entityFilterRepository.floorScopeOf(plannerId)).thenReturn(Optional.of(scope));
    }

    private void verifySynced(UUID plannerId) {
        verify(entityFilterRepository).floorScopeOf(plannerId);
        verify(plannerRepository).existsPublishedById(plannerId);
    }

    private void verifyCleared(UUID plannerId) {
        verifySynced(plannerId);
        verify(entityFilterRepository).deleteByPlannerId(lockOf(plannerId));
        verify(keywordFilterRepository).deleteByPlannerId(lockOf(plannerId));
    }

    private void verifyNotSynced() {
        verify(entityFilterRepository, never()).floorScopeOf(any());
    }

    private static StoredPlanner loadedPlanner() {
        User owner = TestDataFactory.unsavedUser(OWNER_ID);
        StoredPlanner planner = TestDataFactory.planner(owner)
                .id(UUID.randomUUID())
                .category("5F")
                .selectedKeywords(Set.of("Sinking"))
                .published(true)
                .build();
        return planner;
    }

    private static StoredPlanner saved(StoredPlanner before, String title, String category, Set<String> keywords,
            String json) {
        StoredContent stored = before.content();
        return before.saved(new ContentWrite(title, stored.status(), category, keywords, json, stored.schemaVersion(),
                stored.gameContentVersion(), stored.device(), stored.syncVersion() + 1, Instant.EPOCH));
    }
}
