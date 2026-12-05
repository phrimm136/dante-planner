package org.danteplanner.backend.planner.service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.entity.PlannerCatalog;
import org.danteplanner.backend.planner.precondition.PlannerPublishValidator.Publishable;
import org.danteplanner.backend.planner.entity.Publication;
import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.LockedPlanners;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerLockOutcome;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository.FloorScopeRow;
import org.danteplanner.backend.planner.repository.PlannerKeywordFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.repository.RecommendedSql;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.repository.StoredPlanner.StoredContent;
import org.danteplanner.backend.planner.sync.JsonDocuments;
import org.danteplanner.backend.planner.validation.floor.FloorRules;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.user.api.AccountLifecycleParticipant;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Single choke point for the catalog projection.
 */
@Service
@Slf4j
public class PlannerCatalogService implements AccountLifecycleParticipant {

    private final PlannerCatalogRepository catalogRepository;
    private final PlannerRepository plannerRepository;
    private final PlannerStatsRepository statsRepository;
    private final PlannerEntityFilterRepository entityFilterRepository;
    private final PlannerKeywordFilterRepository keywordFilterRepository;
    private final FloorRules floorRules;
    private final ObjectMapper objectMapper;
    private final int recommendedThreshold;

    public PlannerCatalogService(
            PlannerCatalogRepository catalogRepository,
            PlannerRepository plannerRepository,
            PlannerStatsRepository statsRepository,
            PlannerEntityFilterRepository entityFilterRepository,
            PlannerKeywordFilterRepository keywordFilterRepository,
            FloorRules floorRules,
            ObjectMapper objectMapper,
            @Value("${planner.recommended-threshold}") int recommendedThreshold) {
        this.catalogRepository = catalogRepository;
        this.plannerRepository = plannerRepository;
        this.statsRepository = statsRepository;
        this.entityFilterRepository = entityFilterRepository;
        this.keywordFilterRepository = keywordFilterRepository;
        this.floorRules = floorRules;
        this.objectMapper = objectMapper;
        this.recommendedThreshold = recommendedThreshold;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void onBecameVisible(LockedPlanner locked, StoredPlanner planner, Publishable publishable,
            Publication.Published publication) {
        add(locked, planner, publishable, publication);
        syncFilterRows(locked);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void onBecameInvisible(LockedPlanner planner) {
        remove(planner);
        syncFilterRows(planner);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    @Override
    public void accountDeactivated(OwnedAccount account) {
        LockedPlanners<OwnedAccount> owned = plannerRepository.lockAllOwnedBy(account);
        List<UUID> publishedIds = plannerRepository.findPublishedIdsOwnedBy(account.userId());
        int withdrawn = catalogRepository.withdrawAllOwnedBy(owned);
        log.debug("Withdrew {} catalog rows owned by user {}", withdrawn, account.userId());
        syncFilterRowsOf(owned, publishedIds);
        FreshnessDeclarations.declare(new FreshnessScope.Global());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    @Override
    public void accountReactivated(DeactivatedAccount account) {
        LockedPlanners<DeactivatedAccount> owned = plannerRepository.lockAllOwnedBy(account);
        List<UUID> publishedIds = plannerRepository.findPublishedIdsOwnedBy(account.userId());
        int restored = catalogRepository.restoreAllOwnedBy(owned, recommendedThreshold);
        log.debug("Restored {} catalog rows owned by user {}", restored, account.userId());
        syncFilterRowsOf(owned, publishedIds);
        FreshnessDeclarations.declare(new FreshnessScope.Global());
    }

    private void syncFilterRowsOf(LockedPlanners<?> owned, List<UUID> publishedIds) {
        owned.planners().stream().filter(planner -> publishedIds.contains(planner.id())).forEach(this::syncFilterRows);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void onVisibleEditCommitted(LockedPlanner planner, StoredPlanner before, StoredPlanner after) {
        StoredContent saved = after.content();
        catalogRepository.copyScalars(planner, saved.title(), saved.category(), saved.keywords());
        switch (SearchRows.between(before.content(), saved, objectMapper)) {
            case KEEP -> { }
            case REBUILD -> syncFilterRows(planner);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void syncFilterRows(LockedPlanner planner) {
        UUID plannerId = planner.id();
        Option<FloorScopeRow> scope = Option.from(entityFilterRepository.floorScopeOf(plannerId));
        if (plannerRepository.existsPublishedById(plannerId)) {
            entityFilterRepository.rebuildPlannerFilters(planner, scope.fold(this::floorCountOf, () -> 0));
        } else {
            entityFilterRepository.deleteByPlannerId(planner);
            keywordFilterRepository.deleteByPlannerId(planner);
        }
    }

    private int floorCountOf(FloorScopeRow scope) {
        return switch (scope.getPlannerType()) {
            case MIRROR_DUNGEON -> floorRules.floorCount(MDCategory.fromValue(scope.getCategory()));
            case REFRACTED_RAILWAY -> 0;
        };
    }

    private enum SearchRows {
        KEEP,
        REBUILD;

        static SearchRows between(StoredContent before, StoredContent after, ObjectMapper mapper) {
            boolean unchanged = sameDocument(before.json(), after.json(), mapper)
                    && before.keywords().equals(after.keywords())
                    && before.category().equals(after.category());
            return unchanged ? KEEP : REBUILD;
        }

        private static boolean sameDocument(String before, String after, ObjectMapper mapper) {
            try {
                return JsonDocuments.sameDocument(mapper.readTree(before), mapper.readTree(after));
            } catch (JacksonException e) {
                return false;
            }
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void add(LockedPlanner locked, StoredPlanner planner, Publishable publishable,
            Publication.Published publication) {
        boolean recommended = RecommendedSql.isRecommended(
                statsRepository.upvotesOf(planner.id()),
                planner.listing(),
                recommendedThreshold);
        StoredContent content = planner.content();
        catalogRepository.insert(locked, PlannerCatalog.builder()
                .plannerId(planner.id())
                .plannerType(planner.plannerType())
                .category(content.category())
                .title(publishable.title().value())
                .selectedKeywords(content.keywords())
                .firstPublishedAt(publication.firstAt())
                .recommended(recommended)
                .build());
        log.debug("Catalog row added for planner {}", planner.id());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void remove(LockedPlanner planner) {
        catalogRepository.deleteByPlannerId(planner);
        log.debug("Catalog row removed for planner {}", planner.id());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refreshRecommended(LockedPlanner planner) {
        catalogRepository.refreshRecommended(planner, recommendedThreshold);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void refreshRecommendedAfterVote(UUID plannerId) {
        switch (plannerRepository.lock(plannerId)) {
            case PlannerLockOutcome.Locked(LockedPlanner planner) -> {
                refreshRecommended(planner);
                FreshnessDeclarations.declare(new FreshnessScope.Global());
            }
            case PlannerLockOutcome.Absent absent ->
                    log.info("Planner {} has no content row; its recommended flag is not refreshed", plannerId);
        }
    }
}
