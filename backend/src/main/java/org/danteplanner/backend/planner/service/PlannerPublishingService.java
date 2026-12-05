package org.danteplanner.backend.planner.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.moderation.api.ModeratedPlanner;
import org.danteplanner.backend.moderation.api.PlannerModerationOutcome;
import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.planner.dto.PlannerResponse;
import org.danteplanner.backend.planner.dto.OwnerNotificationsResponse;
import org.danteplanner.backend.planner.dto.UpsertPlannerRequest;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.entity.Publication;
import org.danteplanner.backend.planner.entity.PublishOutcome;
import org.danteplanner.backend.planner.entity.WithdrawalOutcome;
import org.danteplanner.backend.planner.gamedata.Stage;
import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.PlannerModerationRepository;
import org.danteplanner.backend.planner.repository.PlannerPublicationRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.sync.SyncVersionValidator.WriteMode;
import org.danteplanner.backend.planner.validation.PlannerContentValidator;
import org.danteplanner.backend.planner.validation.PlannerDocument;
import org.danteplanner.backend.planner.precondition.PlannerCategoryValidator;
import org.danteplanner.backend.planner.precondition.PlannerOwnershipValidator;
import org.danteplanner.backend.planner.precondition.PlannerOwnershipValidator.LiveOwner;
import org.danteplanner.backend.planner.precondition.PlannerOwnershipValidator.OwnedPlanner;
import org.danteplanner.backend.planner.precondition.PlannerPublishValidator;
import org.danteplanner.backend.planner.precondition.PlannerPublishValidator.Publishable;
import org.danteplanner.backend.shared.dto.NotificationSetting;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.service.DomainEventRecorder;
import org.danteplanner.backend.user.api.AccountLocks;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

/**
 * Service for the publish lifecycle of a planner.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlannerPublishingService {

    private final PlannerRepository plannerRepository;
    private final RestrictionCheck restrictionCheck;
    private final PlannerStatsRepository plannerStatsRepository;
    private final PlannerPublicationRepository publicationRepository;
    private final PlannerModerationRepository moderationRepository;
    private final PlannerCommandService plannerCommandService;
    private final PlannerContentValidator contentValidator;
    private final PlannerCatalogService plannerCatalogService;
    private final PlannerSubscriptionService subscriptionService;
    private final PlannerAccessGuard accessGuard;
    private final AccountLocks accountLocks;
    private final PlannerOwnershipValidator ownershipValidator;
    private final PlannerPublishValidator publishValidator;
    private final PlannerCategoryValidator categoryValidator;
    private final DomainEventRecorder domainEventRecorder;
    private final Clock clock;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlannerResponse publish(Long userId, UUID plannerId) {
        UnrestrictedMember owner = restrictionCheck.clear(accountLocks.hold(userId));
        LockedPlanner locked = lockedForOwner(userId, plannerId);

        return applyPublish(locked, owner,
                ownershipValidator.requireOwner(accessGuard.requireAggregate(plannerId), userId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlannerResponse publish(Long userId, UUID deviceId, UUID plannerId, UpsertPlannerRequest content) {
        return plannerCommandService.save(userId, deviceId, plannerId, content, WriteMode.CHECKED,
                restrictionCheck::clear,
                (saved, owner, locked) -> applyPublish(locked, owner,
                        ownershipValidator.requireOwner(saved.planner(), userId)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlannerResponse unpublish(Long userId, UUID plannerId) {
        LockedPlanner locked = lockedForOwner(userId, plannerId);
        return applyUnpublish(locked,
                ownershipValidator.requireOwner(accessGuard.requireAggregate(plannerId), userId));
    }

    private LockedPlanner lockedForOwner(Long userId, UUID plannerId) {
        LiveOwner owner = ownershipValidator.requireLiveOwner(
                plannerId, userId, Option.from(plannerRepository.findOwnershipById(plannerId)));
        return plannerCommandService.lockedOrAbsent(owner.plannerId());
    }

    private PlannerResponse applyPublish(LockedPlanner locked, UnrestrictedMember owner, OwnedPlanner owned) {
        Publishable publishable = publishValidator.requirePublishable(owned.planner());
        MDCategory category;
        try {
            category = categoryValidator.requireCategoryForType(owned.planner().plannerType(),
                    owned.planner().content().category());
        } catch (PlannerValidationException refusal) {
            InvalidCategoryLog.warn(log, refusal);
            throw refusal;
        }
        PlannerDocument document = contentValidator.parse(owned.planner().content().json(), category,
                contentValidator.season(owned.planner().content().gameContentVersion()), Stage.PUBLISH);
        Instant now = clock.instant();
        StoredPlanner planner = switch (document.form()) {
            case MIGRATED -> plannerCommandService.migrate(locked, owned.planner(), document, now);
            case AS_STORED -> owned.planner();
        };

        Publication before = publishable.publication();
        PublishOutcome outcome = publish(locked, owner, before, now);
        switch (outcome) {
            case NONE -> { }
            case FIRST_PUBLISH -> {
                list(locked, owner, planner, publishable, before.published(now));
                domainEventRecorder.recordDomainEvent(DomainEventType.PLANNER_PUBLISHED, planner.id(),
                        Map.of("authorId", planner.userId()));
                logPublished(planner);
            }
            case REPUBLISH -> {
                list(locked, owner, planner, publishable, before.published(now));
                logPublished(planner);
            }
        }
        return PlannerResponse.from(planner, outcome.after(before, now));
    }

    private PublishOutcome publish(LockedPlanner locked, UnrestrictedMember owner, Publication before, Instant now) {
        return switch (before) {
            case Publication.Draft draft -> PublishOutcome.FIRST_PUBLISH.when(
                    WriteOutcome.of(publicationRepository.publishFirst(locked, owner, now)));
            case Publication.Unpublished unpublished -> PublishOutcome.REPUBLISH.when(
                    WriteOutcome.of(publicationRepository.republish(locked, owner)));
            case Publication.Published published -> PublishOutcome.NONE;
        };
    }

    private void list(LockedPlanner locked, UnrestrictedMember owner, StoredPlanner planner, Publishable publishable,
            Publication.Published publication) {
        plannerCatalogService.onBecameVisible(locked, planner, publishable, publication);
        FreshnessDeclarations.declare(new FreshnessScope.Planner(planner.id()), new FreshnessScope.Global());
        subscriptionService.createSubscription(locked, owner);
    }

    private static void logPublished(StoredPlanner planner) {
        log.info("Published planner {} by user {}", planner.id(), planner.userId());
    }

    private PlannerResponse applyUnpublish(LockedPlanner locked, OwnedPlanner owned) {
        StoredPlanner planner = owned.planner();
        switch (plannerCommandService.withdraw(locked, planner)) {
            case NONE -> { }
            case WITHDRAWN -> {
                plannerCatalogService.onBecameInvisible(locked);
                FreshnessDeclarations.declare(new FreshnessScope.Planner(planner.id()),
                        new FreshnessScope.Global());
                log.info("Unpublished planner {} by user {}", planner.id(), planner.userId());
            }
        }
        return PlannerResponse.from(planner, planner.publication().withdrawn());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlannerModerationOutcome withdrawFromPublicView(StaffMember moderator, UUID plannerId,
            ModeratorAction.Withdrawal action) {
        LockedPlanner locked = plannerCommandService.lockedOrAbsent(plannerId);
        StoredPlanner planner = accessGuard.requireAggregate(plannerId);
        ModeratedPlanner moderated = new ModeratedPlanner(planner.id(), planner.content().title(), planner.listing());

        return switch (withdraw(locked, planner, action)) {
            case NONE -> new PlannerModerationOutcome.AlreadyInState(moderated);
            case WITHDRAWN -> {
                plannerCatalogService.onBecameInvisible(locked);
                FreshnessDeclarations.declare(new FreshnessScope.Planner(plannerId), new FreshnessScope.Global());
                yield new PlannerModerationOutcome.Applied(moderated);
            }
        };
    }

    private WithdrawalOutcome withdraw(LockedPlanner locked, StoredPlanner planner,
            ModeratorAction.Withdrawal action) {
        return switch (action) {
            case ModeratorAction.TakeDown takeDown -> WithdrawalOutcome.of(
                            WriteOutcome.of(moderationRepository.takeDown(locked, clock.instant())))
                    .or(plannerCommandService.withdraw(locked, planner));
            case ModeratorAction.Unpublish unpublish -> plannerCommandService.withdraw(locked, planner);
        };
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlannerModerationOutcome changeRecommendedListing(StaffMember moderator, UUID plannerId,
            ModeratorAction.Relisting action) {
        LockedPlanner locked = plannerCommandService.lockedOrAbsent(plannerId);
        StoredPlanner planner = accessGuard.requireAggregate(plannerId);

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return switch (relist(locked, moderator, action, now)) {
            case APPLIED -> {
                plannerCatalogService.refreshRecommended(locked);
                FreshnessDeclarations.declare(new FreshnessScope.Global());
                yield new PlannerModerationOutcome.Applied(new ModeratedPlanner(planner.id(),
                        planner.content().title(), action.listingAt(moderator.userId(), now)));
            }
            case NOTHING -> new PlannerModerationOutcome.AlreadyInState(
                    new ModeratedPlanner(planner.id(), planner.content().title(), planner.listing()));
        };
    }

    private WriteOutcome relist(LockedPlanner locked, StaffMember moderator, ModeratorAction.Relisting action,
            Instant now) {
        return switch (action) {
            case ModeratorAction.Unhide unhide -> WriteOutcome.of(moderationRepository.unhide(locked));
            case ModeratorAction.Hide(String reason) ->
                    WriteOutcome.of(moderationRepository.hide(locked, moderator, reason, now));
        };
    }

    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public int upvoteCount(UUID plannerId) {
        return plannerStatsRepository.upvotesOf(plannerId);
    }


    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OwnerNotificationsResponse setOwnerNotifications(Long userId, UUID plannerId,
            NotificationSetting setting) {
        LockedPlanner locked = lockedForOwner(userId, plannerId);
        OwnedPlanner owned = ownershipValidator.requireOwner(accessGuard.requireAggregate(plannerId), userId);

        switch (WriteOutcome.of(publicationRepository.setOwnerNotifications(locked, setting))) {
            case APPLIED -> FreshnessDeclarations.declare(new FreshnessScope.Planner(plannerId));
            case NOTHING -> throw PlannerAccessGuard.absent(plannerId);
        }

        log.info("User {} set owner notifications for planner {} to {}", userId, owned.planner().id(), setting);
        return OwnerNotificationsResponse.of(setting);
    }
}
