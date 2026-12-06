package org.danteplanner.backend.planner.service;

import org.danteplanner.backend.planner.exception.PlannerConflictException;
import tools.jackson.databind.ObjectMapper;
import com.google.errorprone.annotations.CheckReturnValue;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.danteplanner.backend.moderation.api.RestrictionCheck;
import org.danteplanner.backend.planner.dto.UpsertPlannerRequest;
import org.danteplanner.backend.planner.entity.Device;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.entity.PlannerContent;
import org.danteplanner.backend.planner.entity.PlannerKeywords;
import org.danteplanner.backend.planner.entity.PlannerStatus;
import org.danteplanner.backend.planner.entity.Publication;
import org.danteplanner.backend.planner.entity.WithdrawalOutcome;
import org.danteplanner.backend.planner.exception.PlannerConcurrentWriteException;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.planner.gamedata.Stage;
import org.danteplanner.backend.planner.repository.ContentWrite;
import org.danteplanner.backend.planner.repository.PlannerContentRepository;
import org.danteplanner.backend.planner.repository.PlannerPublicationRepository;
import org.danteplanner.backend.planner.repository.LockedPlanner;
import org.danteplanner.backend.planner.repository.PlannerLockOutcome;
import org.danteplanner.backend.planner.repository.PlannerOwnershipRow;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.planner.precondition.PlannerOwnershipValidator.OwnLive;
import org.danteplanner.backend.moderation.api.UnrestrictedMember;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.repository.StoredPlanner.StoredContent;
import org.danteplanner.backend.planner.sync.CarriedWrite;
import org.danteplanner.backend.planner.precondition.ContentVersionValidator;
import org.danteplanner.backend.planner.precondition.ContentVersionValidator.CreatableVersion;
import org.danteplanner.backend.planner.precondition.ContentVersionValidator.VersionRefusal;
import org.danteplanner.backend.planner.gamedata.GameDataRegistry;
import org.danteplanner.backend.planner.precondition.PlannerCategoryValidator;
import org.danteplanner.backend.planner.precondition.PlannerCategoryValidator.CategoryRefusal;
import org.danteplanner.backend.planner.validation.ContentRefusal;
import org.danteplanner.backend.planner.validation.PlannerContentValidator;
import org.danteplanner.backend.planner.validation.PlannerDocument;
import org.danteplanner.backend.planner.precondition.PlannerLimitValidator;
import org.danteplanner.backend.planner.precondition.PlannerLimitValidator.Room;
import org.danteplanner.backend.planner.precondition.PlannerOwnershipValidator;
import org.danteplanner.backend.planner.precondition.PlannerOwnershipValidator.LiveOwned;
import org.danteplanner.backend.planner.precondition.PlannerPublishValidator.PublishTitle;
import org.danteplanner.backend.planner.sync.PlannerChange;
import org.danteplanner.backend.planner.sync.SyncVersionValidator;
import org.danteplanner.backend.planner.sync.SyncVersionValidator.WriteMode;
import org.danteplanner.backend.planner.sync.WriteArbitration;
import org.danteplanner.backend.shared.freshness.FreshnessDeclarations;
import org.danteplanner.backend.shared.failure.Assignment;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.Result;
import org.danteplanner.backend.shared.failure.WriteOutcome;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.shared.restriction.PrivateWrite;
import org.danteplanner.backend.shared.util.PlannerConstants;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * Service for a planner owner's CRUD write operations.
 */
@Service
@Slf4j
public class PlannerCommandService {

    private static final String TOP_LEVEL_KEYWORDS_METRIC = "planner_keywords_toplevel_total";

    private static final String CONCURRENT_WRITE_METRIC = "planner_concurrent_write_total";

    private final PlannerRepository plannerRepository;
    private final PlannerContentRepository contentRepository;
    private final AccountLocks accountLocks;
    private final PlannerPublicationRepository publicationRepository;
    private final PlannerContentValidator contentValidator;
    private final ContentVersionValidator contentVersionValidator;
    private final PlannerCatalogService plannerCatalogService;
    private final PlannerAccessGuard accessGuard;
    private final RestrictionCheck restrictionCheck;
    private final PlannerCategoryValidator categoryValidator;
    private final PlannerLimitValidator limitValidator;
    private final PlannerOwnershipValidator ownershipValidator;
    private final SyncVersionValidator syncVersionValidator;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    private final int maxPlannersPerUser;
    private final int currentSchemaVersion;

    public PlannerCommandService(
            PlannerRepository plannerRepository,
            PlannerContentRepository contentRepository,
            AccountLocks accountLocks,
            PlannerPublicationRepository publicationRepository,
            PlannerContentValidator contentValidator,
            ContentVersionValidator contentVersionValidator,
            PlannerCatalogService plannerCatalogService,
            PlannerAccessGuard accessGuard,
            RestrictionCheck restrictionCheck,
            PlannerCategoryValidator categoryValidator,
            PlannerLimitValidator limitValidator,
            PlannerOwnershipValidator ownershipValidator,
            SyncVersionValidator syncVersionValidator,
            ObjectMapper objectMapper,
            Clock clock,
            int maxPlannersPerUser,
            int currentSchemaVersion) {
        this(plannerRepository, contentRepository, accountLocks, publicationRepository, contentValidator, contentVersionValidator,
                plannerCatalogService, accessGuard, restrictionCheck, categoryValidator, limitValidator, ownershipValidator,
                syncVersionValidator, objectMapper, clock, new SimpleMeterRegistry(),
                maxPlannersPerUser, currentSchemaVersion);
    }

    @Autowired
    public PlannerCommandService(
            PlannerRepository plannerRepository,
            PlannerContentRepository contentRepository,
            AccountLocks accountLocks,
            PlannerPublicationRepository publicationRepository,
            PlannerContentValidator contentValidator,
            ContentVersionValidator contentVersionValidator,
            PlannerCatalogService plannerCatalogService,
            PlannerAccessGuard accessGuard,
            RestrictionCheck restrictionCheck,
            PlannerCategoryValidator categoryValidator,
            PlannerLimitValidator limitValidator,
            PlannerOwnershipValidator ownershipValidator,
            SyncVersionValidator syncVersionValidator,
            ObjectMapper objectMapper,
            Clock clock,
            MeterRegistry meterRegistry,
            @Value("${planner.max-per-user}") int maxPlannersPerUser,
            GameDataRegistry gameDataRegistry) {
        this(plannerRepository, contentRepository, accountLocks, publicationRepository, contentValidator, contentVersionValidator,
                plannerCatalogService, accessGuard, restrictionCheck, categoryValidator, limitValidator, ownershipValidator,
                syncVersionValidator, objectMapper, clock, meterRegistry,
                maxPlannersPerUser, gameDataRegistry.plannerVersions().schemaVersion());
    }

    private PlannerCommandService(
            PlannerRepository plannerRepository,
            PlannerContentRepository contentRepository,
            AccountLocks accountLocks,
            PlannerPublicationRepository publicationRepository,
            PlannerContentValidator contentValidator,
            ContentVersionValidator contentVersionValidator,
            PlannerCatalogService plannerCatalogService,
            PlannerAccessGuard accessGuard,
            RestrictionCheck restrictionCheck,
            PlannerCategoryValidator categoryValidator,
            PlannerLimitValidator limitValidator,
            PlannerOwnershipValidator ownershipValidator,
            SyncVersionValidator syncVersionValidator,
            ObjectMapper objectMapper,
            Clock clock,
            MeterRegistry meterRegistry,
            int maxPlannersPerUser,
            int currentSchemaVersion) {
        this.plannerRepository = plannerRepository;
        this.contentRepository = contentRepository;
        this.accountLocks = accountLocks;
        this.publicationRepository = publicationRepository;
        this.contentValidator = contentValidator;
        this.contentVersionValidator = contentVersionValidator;
        this.plannerCatalogService = plannerCatalogService;
        this.accessGuard = accessGuard;
        this.restrictionCheck = restrictionCheck;
        this.categoryValidator = categoryValidator;
        this.limitValidator = limitValidator;
        this.ownershipValidator = ownershipValidator;
        this.syncVersionValidator = syncVersionValidator;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
        this.maxPlannersPerUser = maxPlannersPerUser;
        this.currentSchemaVersion = currentSchemaVersion;
    }

    private sealed interface UpsertTarget {

        record Absent() implements UpsertTarget {
        }

        record Private(StoredPlanner planner) implements UpsertTarget {
        }

        record Published(StoredPlanner planner) implements UpsertTarget {
        }

        static UpsertTarget of(Option<StoredPlanner> existing) {
            return existing.fold(UpsertTarget::held, Absent::new);
        }

        private static UpsertTarget held(StoredPlanner planner) {
            return switch (planner.publication()) {
                case Publication.Published published -> new Published(planner);
                case Publication.Draft draft -> new Private(planner);
                case Publication.Unpublished unpublished -> new Private(planner);
            };
        }
    }

    private record SaveAttempt(UpsertPlannerRequest request, Device.Known device, WriteMode mode, int schemaVersion) {

        PlannerChange changeTo(StoredPlanner planner, ObjectMapper mapper) {
            CarriedWrite carried = new CarriedWrite(
                    titleFor(planner),
                    statusFor(planner),
                    request.category(),
                    request.content(),
                    request.contentVersion(),
                    schemaVersion,
                    device);
            return PlannerChange.between(planner.content(), carried, mapper);
        }

        String titleFor(StoredPlanner planner) {
            return request.titleOr(planner.content().title());
        }

        PlannerStatus statusFor(StoredPlanner planner) {
            return request.statusOr(planner.content().status());
        }
    }

    private sealed interface UpsertDecision {

        record Acknowledge() implements UpsertDecision {
        }

        record Write(PlannerChange change) implements UpsertDecision {
        }

        static UpsertDecision of(StoredPlanner planner, SaveAttempt attempt, SyncVersionValidator versions,
                ObjectMapper mapper) {
            PlannerChange change = attempt.changeTo(planner, mapper);
            WriteArbitration arbitration = versions.arbitrate(attempt.mode(),
                    PlannerConflictException.Requested.of(attempt.request().syncVersion()),
                    planner.content().syncVersion(), change);
            return switch (arbitration) {
                case ACK_NO_OP -> new Acknowledge();
                case WRITE -> new Write(change);
            };
        }
    }

    @FunctionalInterface
    interface AfterSave<A, T> {

        T apply(SaveOutcome outcome, A admitted, LockedPlanner planner);
    }

    private ContentWrite contentWrite(StoredPlanner planner, SaveAttempt attempt, PlannerChange change, String title,
            Instant now) {
        UpsertPlannerRequest request = attempt.request();
        StoredContent stored = planner.content();
        MDCategory category = categoryValidator.categoryForType(planner.plannerType(), request.category())
                .orElseThrow(refusal -> InvalidCategoryLog.refused(log, refusal));
        Stage stage = contentValidator.stageOf(planner.publication());
        PlannerDocument document = switch (change.contentSource()) {
            case STORED -> contentValidator.reparseForCategory(stored.json(), category, stage);
            case CARRIED -> contentValidator.parse(request.content(), category,
                    contentValidator.season(request.contentVersion()), stage)
                    .orElseThrow(PlannerContentValidator::refused);
        };
        countTopLevelCopy(TopLevelCopy.of(request.keywordAssignment(), document.keywords()));
        return new ContentWrite(
                title,
                attempt.statusFor(planner),
                category.getValue(),
                document.keywords(),
                document.json(),
                currentSchemaVersion,
                request.contentVersion(),
                attempt.device(),
                stored.syncVersion() + 1,
                now);
    }

    enum TopLevelCopy {
        ABSENT("absent"),
        MATCH("match"),
        MISMATCH("mismatch");

        private final String tag;

        TopLevelCopy(String tag) {
            this.tag = tag;
        }

        static TopLevelCopy of(Assignment<Set<String>> topLevel, Set<String> derived) {
            return switch (topLevel) {
                case Assignment.Keep<Set<String>> _ -> ABSENT;
                case Assignment.Assign<Set<String>>(Set<String> keywords) ->
                        PlannerKeywords.fromClient(keywords).asSet().equals(derived) ? MATCH : MISMATCH;
            };
        }
    }

    private void countTopLevelCopy(TopLevelCopy copy) {
        meterRegistry.counter(TOP_LEVEL_KEYWORDS_METRIC, "outcome", copy.tag).increment();
    }

    private record NewPlanner(UUID id, PlannerType type, ContentWrite write) {
    }

    private record FirstSave(CreatableVersion version, MDCategory category, PlannerDocument document) {
    }

    private sealed interface FirstSaveRefusal {

        record Version(VersionRefusal refusal) implements FirstSaveRefusal {
        }

        record Category(CategoryRefusal refusal) implements FirstSaveRefusal {
        }

        record Content(ContentRefusal refusal) implements FirstSaveRefusal {
        }
    }

    @CheckReturnValue
    private Result<FirstSave, FirstSaveRefusal> firstSave(UpsertPlannerRequest request,
            GameDataRegistry.Snapshot data) {
        return contentVersionValidator.creatableVersion(request.plannerType(), request.contentVersion(),
                        data.plannerVersions())
                .<FirstSaveRefusal>mapRefusal(FirstSaveRefusal.Version::new)
                .flatMap(version -> categoryValidator.categoryForType(version.plannerType(), request.category())
                        .<FirstSaveRefusal>mapRefusal(FirstSaveRefusal.Category::new)
                        .flatMap(category -> PlannerContentValidator.seasonIn(data, version.value())
                                .flatMap(season -> contentValidator.parse(request.content(), category, season,
                                        Stage.DRAFT))
                                .<FirstSaveRefusal>mapRefusal(FirstSaveRefusal.Content::new)
                                .map(document -> new FirstSave(version, category, document))));
    }

    private static PlannerValidationException refused(FirstSaveRefusal refusal) {
        return switch (refusal) {
            case FirstSaveRefusal.Version(VersionRefusal version) -> ContentVersionValidator.refused(version);
            case FirstSaveRefusal.Category(CategoryRefusal category) -> InvalidCategoryLog.refused(log, category);
            case FirstSaveRefusal.Content(ContentRefusal content) -> PlannerContentValidator.refused(content);
        };
    }

    private NewPlanner newPlanner(UUID deviceId, UUID id, UpsertPlannerRequest request,
            Result<FirstSave, FirstSaveRefusal> parsed, Instant savedAt) {
        FirstSave save = parsed.orElseThrow(PlannerCommandService::refused);
        PlannerDocument document = save.document();
        countTopLevelCopy(TopLevelCopy.of(request.keywordAssignment(), document.keywords()));

        return new NewPlanner(id, save.version().plannerType(), new ContentWrite(
                request.titleOr(PlannerConstants.DEFAULT_TITLE),
                request.statusOr(PlannerStatus.DRAFT),
                save.category().getValue(),
                document.keywords(),
                document.json(),
                currentSchemaVersion,
                save.version().value(),
                new Device.Known(deviceId),
                1L,
                savedAt));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SaveOutcome upsertPlanner(Long userId, UUID deviceId, UUID id, UpsertPlannerRequest request,
            WriteMode mode) {
        return save(userId, deviceId, id, request, mode, held -> held, (outcome, held, planner) -> outcome);
    }

    <A, T> T save(Long userId, UUID deviceId, UUID id, UpsertPlannerRequest request, WriteMode mode,
            Function<HeldAccount, A> admission, AfterSave<A, T> then) {
        return switch (Option.from(plannerRepository.findOwnershipById(id))) {
            case Option.None<PlannerOwnershipRow> absent ->
                    create(userId, deviceId, id, request, mode, admission, then);
            case Option.Some<PlannerOwnershipRow> present -> {
                HeldAccount held = accountLocks.hold(userId);
                A admitted = admission.apply(held);
                OwnLive own = ownershipValidator.requireOwnLive(id, userId, present);
                yield switch (plannerRepository.lock(own.plannerId())) {
                    case PlannerLockOutcome.Locked(LockedPlanner planner) ->
                            then.apply(update(held, planner, userId, deviceId, request, mode), admitted, planner);
                    case PlannerLockOutcome.Absent gone -> throw vanished(id);
                };
            }
        };
    }

    private <A, T> T create(Long userId, UUID deviceId, UUID id, UpsertPlannerRequest request, WriteMode mode,
            Function<HeldAccount, A> admission, AfterSave<A, T> then) {
        Result<FirstSave, FirstSaveRefusal> parsed = firstSave(request, contentValidator.gameData());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        OwnedAccount owner = accountLocks.ownNamed(userId);
        A admitted = admission.apply(owner.asHeld());
        switch (WriteOutcome.of(plannerRepository.claim(owner, id, request.plannerType(), now))) {
            case APPLIED -> {
                LockedPlanner claimed = claimedOrVanished(owner, id);
                return then.apply(created(owner, claimed, deviceId, request, parsed, now), admitted, claimed);
            }
            case NOTHING -> { }
        }
        OwnLive own = ownershipValidator.requireOwnLive(id, userId, Option.from(plannerRepository.findOwnershipById(id)));
        LockedPlanner planner = lockedOrVanished(own.plannerId());
        return then.apply(update(owner.asHeld(), planner, userId, deviceId, request, mode), admitted, planner);
    }

    private SaveOutcome created(OwnedAccount owner, LockedPlanner claimed, UUID deviceId,
            UpsertPlannerRequest request, Result<FirstSave, FirstSaveRefusal> parsed, Instant now) {
        Room room = limitValidator.requireRoom(owner, plannerRepository.countActiveOwnedBy(owner), maxPlannersPerUser);
        NewPlanner fresh = newPlanner(deviceId, claimed.id(), request, parsed, now);
        plannerRepository.insertSatellites(claimed, PlannerContent.created(fresh.id(), fresh.write()));
        restrictionCheck.record(new PrivateWrite());
        FreshnessDeclarations.declare(new FreshnessScope.Planner(fresh.id()), new FreshnessScope.User(room.userId()));
        log.info("Created planner {} for user {}", fresh.id(), room.userId());
        return new SaveOutcome.Created(StoredPlanner.created(fresh.id(), room.userId(), fresh.type(), fresh.write()));
    }

    private LockedPlanner claimedOrVanished(OwnedAccount owner, UUID id) {
        return switch (plannerRepository.lockClaimed(owner, id)) {
            case PlannerLockOutcome.Locked(LockedPlanner planner) -> planner;
            case PlannerLockOutcome.Absent gone -> throw vanished(id);
        };
    }

    private LockedPlanner lockedOrVanished(UUID id) {
        return switch (plannerRepository.lock(id)) {
            case PlannerLockOutcome.Locked(LockedPlanner planner) -> planner;
            case PlannerLockOutcome.Absent gone -> throw vanished(id);
        };
    }

    private static PlannerConcurrentWriteException vanished(UUID id) {
        log.warn("Planner {} was found before its lock and gone under it", id);
        return new PlannerConcurrentWriteException(id);
    }

    WithdrawalOutcome withdraw(LockedPlanner locked, StoredPlanner planner) {
        return switch (planner.publication()) {
            case Publication.Draft draft -> WithdrawalOutcome.NONE;
            case Publication.Unpublished unpublished -> WithdrawalOutcome.NONE;
            case Publication.Published published ->
                    WithdrawalOutcome.of(WriteOutcome.of(publicationRepository.unpublish(locked)));
        };
    }

    StoredPlanner migrate(LockedPlanner locked, StoredPlanner planner, PlannerDocument document, Instant now) {
        StoredPlanner migrated = planner.migrated(document.json(), now);
        switch (WriteOutcome.of(contentRepository.migrateContent(locked, planner.content().syncVersion(),
                document.json(), migrated.content().lastModifiedAt()))) {
            case APPLIED -> FreshnessDeclarations.declare(new FreshnessScope.Planner(planner.id()),
                    new FreshnessScope.User(planner.userId()));
            case NOTHING -> {
                reportConcurrentWrite(planner.id(), "migrate");
                throw new PlannerConcurrentWriteException(planner.id());
            }
        }
        return migrated;
    }

    private SaveOutcome update(HeldAccount held, LockedPlanner locked, Long userId, UUID deviceId,
            UpsertPlannerRequest request, WriteMode mode) {
        SaveAttempt attempt = new SaveAttempt(request, new Device.Known(deviceId), mode, currentSchemaVersion);
        return switch (UpsertTarget.of(Option.from(plannerRepository.findAggregateForOwner(locked.id(), userId)))) {
            case UpsertTarget.Absent absent -> throw PlannerAccessGuard.absent(locked.id());
            case UpsertTarget.Private(StoredPlanner planner) -> {
                logFound(planner, mode);
                restrictionCheck.record(new PrivateWrite());
                yield switch (UpsertDecision.of(planner, attempt, syncVersionValidator, objectMapper)) {
                    case UpsertDecision.Acknowledge acknowledge -> acknowledge(planner, request);
                    case UpsertDecision.Write(PlannerChange change) -> new SaveOutcome.Updated(update(planner, attempt,
                            change, attempt.titleFor(planner),
                            write -> contentRepository.replaceAtVersion(locked, planner.content().syncVersion(), write)));
                };
            }
            case UpsertTarget.Published(StoredPlanner planner) -> {
                logFound(planner, mode);
                UnrestrictedMember owner = restrictionCheck.clear(held);
                yield switch (UpsertDecision.of(planner, attempt, syncVersionValidator, objectMapper)) {
                    case UpsertDecision.Acknowledge acknowledge -> acknowledge(planner, request);
                    case UpsertDecision.Write(PlannerChange change) ->
                            new SaveOutcome.Updated(updatePublished(locked, owner, planner, attempt, change));
                };
            }
        };
    }

    private StoredPlanner updatePublished(LockedPlanner locked, UnrestrictedMember owner, StoredPlanner planner,
            SaveAttempt attempt, PlannerChange change) {
        PublishTitle title = PublishTitle.parse(attempt.titleFor(planner))
                .orElseThrow(PlannerValidationException::refusing);
        StoredPlanner saved = update(planner, attempt, change, title.value(), write -> contentRepository
                .replacePublishedAtVersion(locked, owner, planner.content().syncVersion(), write));
        plannerCatalogService.onVisibleEditCommitted(locked, planner, saved);
        FreshnessDeclarations.declare(new FreshnessScope.Global());
        return saved;
    }

    private static void logFound(StoredPlanner planner, WriteMode mode) {
        log.info("Planner {} exists for user {}, updating (force={})",
                planner.id(), planner.userId(), mode == WriteMode.FORCED);
    }

    private SaveOutcome acknowledge(StoredPlanner planner, UpsertPlannerRequest request) {
        log.info("Upsert of planner {} would move no field, acknowledging syncVersion {} without a write",
                planner.id(), planner.content().syncVersion());
        countTopLevelCopy(TopLevelCopy.of(request.keywordAssignment(),
                PlannerKeywords.fromContent(planner.content().json()).asSet()));
        return new SaveOutcome.Acknowledged(planner);
    }

    private StoredPlanner update(StoredPlanner planner, SaveAttempt attempt, PlannerChange change, String title,
            ToIntFunction<ContentWrite> replace) {
        ContentWrite write = contentWrite(planner, attempt, change, title, clock.instant());
        switch (WriteOutcome.of(replace.applyAsInt(write))) {
            case APPLIED -> { }
            case NOTHING -> {
                reportConcurrentWrite(planner.id(), "replace");
                throw new PlannerConcurrentWriteException(planner.id());
            }
        }
        log.info("Updated planner {} via upsert, new syncVersion: {}", planner.id(), write.syncVersion());

        FreshnessDeclarations.declare(new FreshnessScope.Planner(planner.id()),
                new FreshnessScope.User(planner.userId()));
        return planner.saved(write);
    }

    private void reportConcurrentWrite(UUID plannerId, String statement) {
        log.error("Planner {} content row matched no row on {} under its lock", plannerId, statement);
        meterRegistry.counter(CONCURRENT_WRITE_METRIC, "statement", statement).increment();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deletePlanner(Long userId, UUID id) {
        LiveOwned owned =
                ownershipValidator.requireLiveOwnedBy(id, userId, Option.from(plannerRepository.findOwnershipById(id)));
        LockedPlanner locked = lockedOrAbsent(owned.plannerId());
        StoredPlanner planner = accessGuard.findPlannerOrThrow(userId, id);

        switch (withdraw(locked, planner)) {
            case NONE -> { }
            case WITHDRAWN -> log.info("Auto-unpublished planner {} before deletion", id);
        }

        switch (WriteOutcome.of(contentRepository.markDeleted(locked, clock.instant()))) {
            case APPLIED -> { }
            case NOTHING -> throw PlannerAccessGuard.absent(id);
        }
        plannerCatalogService.onBecameInvisible(locked);
        FreshnessDeclarations.declare(new FreshnessScope.Planner(id), new FreshnessScope.User(planner.userId()),
                new FreshnessScope.Global());
        log.info("Soft deleted planner {} for user {}", id, userId);
    }

    LockedPlanner lockedOrAbsent(UUID id) {
        return switch (plannerRepository.lock(id)) {
            case PlannerLockOutcome.Locked(LockedPlanner planner) -> planner;
            case PlannerLockOutcome.Absent gone -> throw PlannerAccessGuard.absent(id);
        };
    }
}
