package org.danteplanner.backend.planner.service;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.entity.PlannerKeywords;
import org.danteplanner.backend.planner.repository.PlannerDriftAuditRepository;
import org.danteplanner.backend.planner.repository.PlannerDriftAuditRepository.ContentDocumentRow;
import org.danteplanner.backend.planner.repository.PlannerDriftAuditRepository.ContentKeywordRow;
import org.danteplanner.backend.planner.repository.PlannerDriftAuditRepository.EntityFilterRow;
import org.danteplanner.backend.planner.repository.PlannerDriftAuditRepository.KeywordFilterRow;
import org.danteplanner.backend.planner.searchindex.PlannerContentEntityExtractor;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.freshness.FreshnessExempt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@Slf4j
public class PlannerDriftReconciler {

    private static final String METRIC_NAME = "planner_reconciler_drift_total";

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final PlannerDriftAuditRepository auditRepository;
    private final PlannerContentEntityExtractor entityExtractor;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final int recommendedThreshold;

    public PlannerDriftReconciler(
            PlannerDriftAuditRepository auditRepository,
            PlannerContentEntityExtractor entityExtractor,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry,
            @Value("${planner.recommended-threshold}") int recommendedThreshold) {
        this.auditRepository = auditRepository;
        this.entityExtractor = entityExtractor;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.recommendedThreshold = recommendedThreshold;
    }

    public record DriftRecord(UUID plannerId, String kind, String expected, String actual) {
    }

    private record ExpectedIndexes(Map<UUID, Set<String>> entities, Map<UUID, Set<String>> keywords,
            Set<UUID> unreadable) {

        private ExpectedIndexes {
            entities = Map.copyOf(entities);
            keywords = Map.copyOf(keywords);
            unreadable = Set.copyOf(unreadable);
        }
    }

    /**
     * {@code @SchedulerLock} over the shared auth Redis lock store ensures the
     * pass fires once across the fleet, not once per pod. A refused pod's call returns null rather
     * than an empty list.
     */
    @Scheduled(cron = "${planner.reconciler.cron:0 0 4 * * *}")
    @SchedulerLock(name = "reconcilePlannerDrift", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    @FreshnessExempt(reason = "scheduled drift reconcile runs with no request bound and answers no reader")
    @Transactional(readOnly = true)
    public List<DriftRecord> reconcile() {
        List<DriftRecord> records = Stream.of(
                        auditUpvotes(),
                        auditCommentCounts(),
                        auditCatalogMembership(),
                        auditCatalogScalars(),
                        auditContentKeywords(),
                        auditCatalogKeywords(),
                        auditFilters(),
                        auditRecommended(),
                        auditRecommendedNotification())
                .flatMap(List::stream)
                .toList();
        records.forEach(this::emit);
        log.info("Planner drift reconciliation finished: {} drifted finding(s)", records.size());
        return records;
    }

    private void emit(DriftRecord record) {
        log.warn("Planner drift detected: planner={} kind={} expected={} actual={}",
                record.plannerId(), record.kind(), record.expected(), record.actual());
        meterRegistry.counter(METRIC_NAME, "kind", record.kind()).increment();
    }

    private List<DriftRecord> auditUpvotes() {
        return auditRepository.driftedUpvoteCounters().stream()
                .map(row -> new DriftRecord(row.plannerId(), "upvotes",
                        String.valueOf(row.recounted()), String.valueOf(row.counter())))
                .toList();
    }

    private List<DriftRecord> auditCommentCounts() {
        return auditRepository.driftedCommentCounters().stream()
                .map(row -> new DriftRecord(row.plannerId(), "comment_count",
                        String.valueOf(row.recounted()), String.valueOf(row.counter())))
                .toList();
    }

    private List<DriftRecord> auditCatalogMembership() {
        return Stream.concat(
                        auditRepository.visiblePlannersWithoutCatalogRow().stream()
                                .map(plannerId -> new DriftRecord(plannerId, "catalog_membership",
                                        "row present", "row missing")),
                        auditRepository.catalogRowsWithoutVisiblePlanner().stream()
                                .map(plannerId -> new DriftRecord(plannerId, "catalog_membership",
                                        "row absent", "row present")))
                .toList();
    }

    private List<DriftRecord> auditCatalogScalars() {
        return auditRepository.driftedCatalogScalars().stream()
                .map(row -> new DriftRecord(row.plannerId(), "catalog_" + row.field(),
                        String.valueOf(row.expected()), String.valueOf(row.actual())))
                .toList();
    }

    private List<DriftRecord> auditCatalogKeywords() {
        return auditRepository.catalogKeywordPairs().stream()
                .map(row -> indexDrift("catalog_keywords", row.plannerId(),
                        keywordsAsServed(row.plannerId(), "content", row.contentKeywords()),
                        keywordsAsServed(row.plannerId(), "catalog", row.catalogKeywords())))
                .flatMap(Option::stream)
                .toList();
    }

    private List<DriftRecord> auditContentKeywords() {
        List<DriftRecord> records = new ArrayList<>();
        for (ContentKeywordRow row : auditRepository.contentKeywordPairs()) {
            Set<String> want;
            try {
                want = jsonOf(row.contentKeywords())
                        .fold(selection -> PlannerKeywords.fromSelection(selection).asSet(), Set::of);
            } catch (JacksonException e) {
                log.warn("Unreadable content keywords for planner {} during reconciliation: {}",
                        row.plannerId(), e.getMessage());
                continue;
            }
            indexDrift("content_keywords", row.plannerId(), want,
                    keywordsAsServed(row.plannerId(), "column", row.columnKeywords())).ifSome(records::add);
        }
        return records;
    }

    private Option<JsonNode> jsonOf(String column) {
        return Option.fromNullable(column)
                .filter(json -> !json.isBlank())
                .map(json -> objectMapper.readTree(json));
    }

    private Set<String> keywordsAsServed(UUID plannerId, String side, String keywordsJson) {
        if (keywordsJson == null || keywordsJson.isBlank()) {
            return Set.of();
        }
        try {
            return PlannerKeywords.fromStorage(objectMapper.readValue(keywordsJson, STRING_LIST)).asSet();
        } catch (JacksonException | IllegalArgumentException e) {
            log.warn("Unreadable {} keywords for planner {} during reconciliation: {}",
                    side, plannerId, e.getMessage());
            return Set.of();
        }
    }

    private List<DriftRecord> auditFilters() {
        ExpectedIndexes expected = rebuildExpectedIndexes();
        return Stream.of(
                        compareIndex("entity_filter", expected.entities(), actualEntityIndex(),
                                expected.unreadable()),
                        compareIndex("keyword_filter", expected.keywords(), actualKeywordIndex(),
                                expected.unreadable()))
                .flatMap(List::stream)
                .toList();
    }

    private ExpectedIndexes rebuildExpectedIndexes() {
        Map<UUID, Set<String>> entitiesByPlanner = new HashMap<>();
        Map<UUID, Set<String>> keywordsByPlanner = new HashMap<>();
        Set<UUID> unreadable = new HashSet<>();
        for (ContentDocumentRow row : auditRepository.visibleContentDocuments()) {
            UUID plannerId = row.plannerId();
            Option<JsonNode> content;
            Set<String> entities;
            try {
                content = jsonOf(row.content());
                entities = content.fold(tree -> entityKeys(row.category(), tree), Set::of);
            } catch (JacksonException | IllegalArgumentException e) {
                log.warn("Unreadable content for planner {} during reconciliation: {}", plannerId, e.getMessage());
                log.warn("Planner {} skipped this reconciliation cycle: stored content could not be read",
                        plannerId);
                unreadable.add(plannerId);
                continue;
            }
            entitiesByPlanner.put(plannerId, entities);
            keywordsByPlanner.put(plannerId,
                    content.fold(tree -> PlannerKeywords.fromContent(tree).asSet(), Set::of));
        }
        return new ExpectedIndexes(entitiesByPlanner, keywordsByPlanner, unreadable);
    }

    private Set<String> entityKeys(String category, JsonNode content) {
        Set<String> keys = new HashSet<>();
        for (PlannerContentEntityExtractor.EntityRef ref
                : entityExtractor.extract(content, MDCategory.fromValue(category))) {
            keys.add(ref.type().name() + ":" + ref.id());
        }
        return keys;
    }

    private Map<UUID, Set<String>> actualEntityIndex() {
        return auditRepository.entityFilterEntries().stream()
                .collect(Collectors.groupingBy(EntityFilterRow::plannerId,
                        Collectors.mapping(row -> row.entityType() + ":" + row.entityId(),
                                Collectors.toSet())));
    }

    private Map<UUID, Set<String>> actualKeywordIndex() {
        return auditRepository.keywordFilterEntries().stream()
                .collect(Collectors.groupingBy(KeywordFilterRow::plannerId,
                        Collectors.mapping(KeywordFilterRow::keyword, Collectors.toSet())));
    }

    private List<DriftRecord> compareIndex(String kind, Map<UUID, Set<String>> expected,
            Map<UUID, Set<String>> actual, Set<UUID> unreadable) {
        return comparablePlannerIds(expected, actual, unreadable).stream()
                .map(plannerId -> indexDrift(kind, plannerId,
                        expected.getOrDefault(plannerId, Set.of()),
                        actual.getOrDefault(plannerId, Set.of())))
                .flatMap(Option::stream)
                .toList();
    }

    private Set<UUID> comparablePlannerIds(Map<UUID, Set<String>> expected,
            Map<UUID, Set<String>> actual, Set<UUID> unreadable) {
        Set<UUID> plannerIds = new HashSet<>(expected.keySet());
        plannerIds.addAll(actual.keySet());
        plannerIds.removeAll(unreadable);
        return plannerIds;
    }

    private static Option<DriftRecord> indexDrift(String kind, UUID plannerId, Set<String> want,
            Set<String> have) {
        return want.equals(have)
                ? new Option.None<>()
                : new Option.Some<>(new DriftRecord(plannerId, kind, String.valueOf(want), String.valueOf(have)));
    }

    private List<DriftRecord> auditRecommended() {
        return auditRepository.driftedRecommendedFlags(recommendedThreshold).stream()
                .map(row -> new DriftRecord(row.plannerId(), "recommended",
                        String.valueOf(row.derived()), String.valueOf(row.recommended())))
                .toList();
    }

    private List<DriftRecord> auditRecommendedNotification() {
        return auditRepository.stampedRecommendationsWithoutEffect().stream()
                .map(plannerId -> new DriftRecord(plannerId, "recommended_notification",
                        "event or notification row", "neither"))
                .toList();
    }
}
