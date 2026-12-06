package org.danteplanner.backend.planner.gamedata;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.IntNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;
import org.danteplanner.backend.shared.failure.Option;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;

public record PlannerIdMigrations(Map<Kind, Map<String, String>> renames, Map<Kind, Set<String>> drops) {

    public enum Kind {
        IDENTITY("identity"),
        EGO("ego"),
        EGO_GIFT("egoGift"),
        THEME_PACK("themePack"),
        START_BUFF("startBuff");

        private final String key;

        Kind(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        static Kind fromKey(String key) {
            return Arrays.stream(values())
                    .filter(kind -> kind.key.equals(key))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "unknown entity type '" + key + "'; expected one of "
                                    + Arrays.stream(values()).map(Kind::key).toList()));
        }
    }

    private static final String RENAME = "rename";
    private static final String DROP = "drop";
    private static final Set<String> SECTION_KEYS = Set.of(RENAME, DROP);
    private static final String REQUIRED_EGO_TYPE = "ZAYIN";

    public static final PlannerIdMigrations EMPTY = new PlannerIdMigrations(Map.of(), Map.of());

    public PlannerIdMigrations {
        renames = Map.copyOf(copyRenames(renames));
        drops = Map.copyOf(copyDrops(drops));
    }

    public static PlannerIdMigrations parse(JsonNode root) {
        if (!root.isObject()) {
            throw new IllegalArgumentException("root must be an object keyed by entity type");
        }

        Map<Kind, Map<String, String>> renames = new EnumMap<>(Kind.class);
        Map<Kind, Set<String>> drops = new EnumMap<>(Kind.class);

        for (Map.Entry<String, JsonNode> entry : root.properties()) {
            Kind kind = Kind.fromKey(entry.getKey());
            JsonNode section = entry.getValue();
            if (!section.isObject()) {
                throw new IllegalArgumentException("'" + kind.key() + "' must be an object");
            }
            for (String field : iterable(section)) {
                if (!SECTION_KEYS.contains(field)) {
                    throw new IllegalArgumentException(
                            "'" + kind.key() + "' has unknown field '" + field + "'; expected rename or drop");
                }
            }
            renames.put(kind, parseRenames(kind, section.path(RENAME)));
            drops.put(kind, parseDrops(kind, section.path(DROP)));
        }

        return new PlannerIdMigrations(renames, drops);
    }

    private static Map<String, String> parseRenames(Kind kind, JsonNode node) {
        Map<String, String> renames = new HashMap<>();
        if (node.isMissingNode()) {
            return renames;
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("'" + kind.key() + ".rename' must be an object");
        }
        for (Map.Entry<String, JsonNode> rename : node.properties()) {
            if (!rename.getValue().isString() || rename.getValue().asString().isEmpty()) {
                throw new IllegalArgumentException("'" + kind.key() + ".rename." + rename.getKey()
                        + "' must be a non-empty string id");
            }
            renames.put(rename.getKey(), rename.getValue().asString());
        }
        return renames;
    }

    private static Set<String> parseDrops(Kind kind, JsonNode node) {
        Set<String> drops = new HashSet<>();
        if (node.isMissingNode()) {
            return drops;
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException("'" + kind.key() + ".drop' must be an array");
        }
        for (JsonNode id : node) {
            if (!id.isString() || id.asString().isEmpty()) {
                throw new IllegalArgumentException("'" + kind.key() + ".drop' must hold non-empty string ids");
            }
            drops.add(id.asString());
        }
        return drops;
    }

    public List<String> inconsistenciesWith(Map<Kind, Predicate<String>> known) {
        List<String> problems = new ArrayList<>();
        for (Kind kind : Kind.values()) {
            Predicate<String> exists = id -> knownOf(kind, known).test(id);
            Map<String, String> kindRenames = renames.getOrDefault(kind, Map.of());
            Set<String> kindDrops = drops.getOrDefault(kind, Set.of());

            kindRenames.forEach((from, to) -> {
                if (!exists.test(to)) {
                    problems.add(kind.key() + " rename " + from + " -> " + to + ": target is not in the game data");
                }
                if (kindRenames.containsKey(to)) {
                    problems.add(kind.key() + " rename " + from + " -> " + to + ": target is itself renamed");
                }
                if (kindDrops.contains(to)) {
                    problems.add(kind.key() + " rename " + from + " -> " + to + ": target is dropped");
                }
                if (kindDrops.contains(from)) {
                    problems.add(kind.key() + " id " + from + " is both renamed and dropped");
                }
            });
            kindDrops.forEach(id -> {
                if (kind == Kind.IDENTITY) {
                    problems.add("identity drop " + id + ": an equipped identity has no empty form; supply a rename");
                }
                if (kind == Kind.THEME_PACK) {
                    problems.add("themePack drop " + id + ": a floor's theme pack has no empty form; supply a rename");
                }
                if (exists.test(id)) {
                    problems.add(kind.key() + " drop " + id + ": id is still in the game data");
                }
            });
        }
        return problems;
    }

    private static Predicate<String> knownOf(Kind kind, Map<Kind, Predicate<String>> known) {
        Predicate<String> ids = known.get(kind);
        if (ids == null) {
            throw new IllegalArgumentException("no known ids were supplied for " + kind.key());
        }
        return ids;
    }

    public JsonNode normalize(JsonNode content) {
        if (!content.isObject()) {
            return content;
        }
        ObjectNode root = ((ObjectNode) content).deepCopy();

        normalizeEquipment(root.path("equipment"));
        normalizeGiftArray(root.path("selectedGiftIds"));
        normalizeGiftArray(root.path("observationGiftIds"));
        normalizeGiftArray(root.path("comprehensiveGiftIds"));
        normalizeBuffArray(root.path("selectedBuffIds"));
        normalizeFloors(root.path("floorSelections"));

        return root;
    }

    private void normalizeEquipment(JsonNode equipment) {
        if (!equipment.isObject()) {
            return;
        }
        for (Map.Entry<String, JsonNode> sinner : equipment.properties()) {
            JsonNode sinnerEquipment = sinner.getValue();
            if (!sinnerEquipment.isObject()) {
                continue;
            }
            renameIdField(sinnerEquipment.path("identity"), Kind.IDENTITY);

            JsonNode egos = sinnerEquipment.path("egos");
            if (!egos.isObject()) {
                continue;
            }
            List<String> droppedSlots = new ArrayList<>();
            for (Map.Entry<String, JsonNode> slot : egos.properties()) {
                renameIdField(slot.getValue(), Kind.EGO);
                JsonNode idNode = slot.getValue().path("id");
                if (!REQUIRED_EGO_TYPE.equals(slot.getKey()) && idNode.isString()
                        && isDropped(Kind.EGO, idNode.asString())) {
                    droppedSlots.add(slot.getKey());
                }
            }
            ((ObjectNode) egos).remove(droppedSlots);
        }
    }

    private void renameIdField(JsonNode owner, Kind kind) {
        if (!owner.isObject()) {
            return;
        }
        JsonNode idNode = owner.path("id");
        if (idNode.isString()) {
            ((ObjectNode) owner).put("id", renamed(kind, idNode.asString()));
        }
    }

    private void normalizeGiftArray(JsonNode array) {
        rewriteArray(array, element -> {
            if (!element.isString()) {
                return new Option.Some<>(element);
            }
            String giftId = element.asString();
            Matcher matcher = GameDataRegistry.GIFT_ENHANCEMENT_PATTERN.matcher(giftId);
            String base = matcher.matches() ? matcher.group(1) : giftId;
            String enhancement = giftId.substring(0, giftId.length() - base.length());
            if (isDropped(Kind.EGO_GIFT, base)) {
                return new Option.None<>();
            }
            return new Option.Some<>(StringNode.valueOf(enhancement + renamed(Kind.EGO_GIFT, base)));
        });
    }

    private void normalizeBuffArray(JsonNode array) {
        rewriteArray(array, element -> {
            if (!element.isIntegralNumber() || !element.canConvertToInt()) {
                return new Option.Some<>(element);
            }
            String buffId = String.valueOf(element.asInt());
            if (isDropped(Kind.START_BUFF, buffId)) {
                return new Option.None<>();
            }
            String target = renamed(Kind.START_BUFF, buffId);
            return new Option.Some<>(target.equals(buffId) ? element : IntNode.valueOf(Integer.parseInt(target)));
        });
    }

    private static void rewriteArray(JsonNode array, Function<JsonNode, Option<JsonNode>> migrate) {
        if (!array.isArray()) {
            return;
        }
        ArrayNode elements = (ArrayNode) array;
        List<JsonNode> migrated = new ArrayList<>();
        Set<JsonNode> renamedValues = new HashSet<>();
        for (JsonNode element : elements) {
            migrate.apply(element).ifSome(result -> {
                if (!result.equals(element)) {
                    renamedValues.add(result);
                }
                migrated.add(result);
            });
        }

        Set<JsonNode> kept = new HashSet<>();
        elements.removeAll();
        for (JsonNode element : migrated) {
            if (renamedValues.contains(element) && !kept.add(element)) {
                continue;
            }
            elements.add(element);
        }
    }

    private void normalizeFloors(JsonNode floors) {
        if (!floors.isArray()) {
            return;
        }
        for (JsonNode floor : floors) {
            if (!floor.isObject()) {
                continue;
            }
            JsonNode themePackNode = floor.path("themePackId");
            if (themePackNode.isString()) {
                ((ObjectNode) floor).put("themePackId", renamed(Kind.THEME_PACK, themePackNode.asString()));
            }
            normalizeGiftArray(floor.path("giftIds"));
        }
    }

    private String renamed(Kind kind, String id) {
        return renames.getOrDefault(kind, Map.of()).getOrDefault(id, id);
    }

    private boolean isDropped(Kind kind, String id) {
        return drops.getOrDefault(kind, Set.of()).contains(id);
    }

    private static Iterable<String> iterable(JsonNode node) {
        return node.propertyNames();
    }

    private static Map<Kind, Map<String, String>> copyRenames(Map<Kind, Map<String, String>> source) {
        Map<Kind, Map<String, String>> copy = new EnumMap<>(Kind.class);
        source.forEach((kind, map) -> copy.put(kind, Map.copyOf(map)));
        return copy;
    }

    private static Map<Kind, Set<String>> copyDrops(Map<Kind, Set<String>> source) {
        Map<Kind, Set<String>> copy = new EnumMap<>(Kind.class);
        source.forEach((kind, set) -> copy.put(kind, Set.copyOf(set)));
        return copy;
    }
}
