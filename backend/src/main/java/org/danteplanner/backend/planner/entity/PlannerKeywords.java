package org.danteplanner.backend.planner.entity;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

public final class PlannerKeywords {

    public static final Set<String> VALID_KEYWORDS = Set.of(
            "Combustion", "Laceration", "Vibration", "Burst", "Sinking", "Breath", "Charge",
            "Slash", "Penetrate", "Hit",
            "CRIMSON", "SCARLET", "AMBER", "SHAMROCK", "AZURE", "INDIGO", "VIOLET",
            "9154",
            "Assemble", "KnowledgeExplored", "AaCePcBt", "SwordPlayOfTheHomeland",
            "EchoOfMansion", "TimeSuspend", "EmergencyChargeForceField", "BloodDinner",
            "BlackCloud", "RetaliationBook", "HeishouSynergy",
            "Bullet", "BlessingOfIndexPrescriptAlly", "Inspire",
            "9828", "SojiRyoshuEntangle", "DawnTeam"
    );

    private static final Map<String, String> RENAME_MAP = Map.of(
            "AccelBullet", "9828",
            "ChargeLoad", "EmergencyChargeForceField"
    );

    private static final Map<String, String> FILTER_RENAME_MAP = Collections.unmodifiableMap(RENAME_MAP.entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (kept, duplicate) -> kept,
                    () -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER))));

    private static final String CONTENT_FIELD = "selectedKeywords";

    private static final ObjectMapper MAPPER = JsonMapper.builderWithJackson2Defaults().build();

    private final Set<String> keywords;
    private final Set<String> dropped;

    private PlannerKeywords(Set<String> keywords, Set<String> dropped) {
        this.keywords = Collections.unmodifiableSet(new LinkedHashSet<>(keywords));
        this.dropped = Collections.unmodifiableSet(new LinkedHashSet<>(dropped));
    }

    public static PlannerKeywords fromClient(Collection<String> raw) {
        return normalize(raw);
    }

    public static PlannerKeywords fromStorage(Collection<String> stored) {
        return normalize(stored);
    }

    public static PlannerKeywords fromContent(String contentJson) {
        try {
            return fromContent(MAPPER.readTree(contentJson));
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Planner content is not JSON", e);
        }
    }

    public static PlannerKeywords fromContent(JsonNode root) {
        return fromSelection(root.path(CONTENT_FIELD));
    }

    public static PlannerKeywords fromSelection(List<String> selected) {
        return normalize(selected);
    }

    public static PlannerKeywords fromSelection(JsonNode selected) {
        if (!selected.isArray()) {
            return new PlannerKeywords(Set.of(), Set.of());
        }
        List<String> named = new ArrayList<>();
        Set<String> unnamed = new HashSet<>();
        for (JsonNode element : selected) {
            if (element.isString()) {
                named.add(element.asString());
            } else {
                unnamed.add(element.toString());
            }
        }
        PlannerKeywords normalized = normalize(named);
        unnamed.addAll(normalized.dropped);
        return new PlannerKeywords(normalized.keywords, unnamed);
    }

    public static boolean isKnown(String keyword) {
        return VALID_KEYWORDS.contains(remap(keyword));
    }

    public static String filterKeyword(String keyword) {
        return FILTER_RENAME_MAP.getOrDefault(keyword, keyword);
    }

    private static String remap(String keyword) {
        return RENAME_MAP.getOrDefault(keyword, keyword);
    }


    private static PlannerKeywords normalize(Collection<String> raw) {
        if (raw == null) {
            return new PlannerKeywords(Set.of(), Set.of());
        }
        Set<String> remapped = raw.stream()
                .filter(k -> k != null && !k.isEmpty())
                .map(PlannerKeywords::remap)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> dropped = remapped.stream()
                .filter(k -> !VALID_KEYWORDS.contains(k))
                .collect(Collectors.toSet());
        remapped.retainAll(VALID_KEYWORDS);
        return new PlannerKeywords(remapped, dropped);
    }

    public Set<String> asSet() {
        return new LinkedHashSet<>(keywords);
    }

    public Set<String> dropped() {
        return dropped;
    }

    public boolean isEmpty() {
        return keywords.isEmpty();
    }
}
