package org.danteplanner.backend.planner.gamedata;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.planner.gamedata.PlannerIdMigrations.Kind;
import org.danteplanner.backend.shared.MutableState;
import org.danteplanner.backend.shared.failure.Option;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@Slf4j
public class GameDataRegistry {

    static final Pattern GIFT_ENHANCEMENT_PATTERN = Pattern.compile("^[12]?(9\\d{3})$");

    public static final String ID_MIGRATIONS_FILE = "idMigrations.json";

    static final String PLANNER_VERSIONS_FILE = "plannerVersions.json";

    public static final String FLOOR_RULES_FILE = "plannerFloorRules.json";

    private record Season(Set<String> startBuffIds, Map<String, Set<String>> startGiftPools, int identityMaxLevel) {

        private Season {
            startBuffIds = Set.copyOf(startBuffIds);
            startGiftPools = Map.copyOf(startGiftPools);
        }

        private boolean isPopulated() {
            return !startBuffIds.isEmpty() && !startGiftPools.isEmpty();
        }
    }

    private sealed interface Held {

        record Unloaded() implements Held {
        }
    }


    public record Snapshot(
            Set<String> identityIds,
            Set<String> egoIds,
            Set<String> egoGiftIds,
            Set<String> themePackIds,
            Map<Integer, Season> seasons,
            Map<String, List<String>> egoGiftThemePackMap,
            Map<String, Integer> egoMaxThreadspin,
            PlannerIdMigrations idMigrations,
            PlannerVersions plannerVersions,
            FloorRuleTable floorRules) implements Held {

        public Snapshot {
            identityIds = Set.copyOf(identityIds);
            egoIds = Set.copyOf(egoIds);
            egoGiftIds = Set.copyOf(egoGiftIds);
            themePackIds = Set.copyOf(themePackIds);
            seasons = Map.copyOf(seasons);
            egoGiftThemePackMap = Map.copyOf(egoGiftThemePackMap);
            egoMaxThreadspin = Map.copyOf(egoMaxThreadspin);
            List<String> problems = idMigrations.inconsistenciesWith(
                    knownIds(identityIds, egoIds, egoGiftIds, themePackIds, seasons));
            if (!problems.isEmpty()) {
                throw new IllegalStateException(ID_MIGRATIONS_FILE + " disagrees with the game data: " + problems);
            }
        }

        private static Map<Kind, Predicate<String>> knownIds(Set<String> identityIds, Set<String> egoIds,
                Set<String> egoGiftIds, Set<String> themePackIds, Map<Integer, Season> seasons) {
            Map<Kind, Predicate<String>> known = new EnumMap<>(Kind.class);
            known.put(Kind.IDENTITY, identityIds::contains);
            known.put(Kind.EGO, egoIds::contains);
            known.put(Kind.EGO_GIFT, egoGiftIds::contains);
            known.put(Kind.THEME_PACK, themePackIds::contains);
            known.put(Kind.START_BUFF, id -> seasons.values().stream()
                    .anyMatch(season -> season.startBuffIds().contains(id)));
            return known;
        }

        private boolean isPopulated() {
            return !identityIds.isEmpty()
                    && !egoIds.isEmpty()
                    && !egoGiftIds.isEmpty()
                    && !themePackIds.isEmpty()
                    && !seasons.isEmpty()
                    && seasons.values().stream().allMatch(Season::isPopulated)
                    && !egoGiftThemePackMap.isEmpty();
        }

        public boolean hasIdentity(String id) {
            return identityIds().contains(id);
        }

        public boolean hasEgo(String id) {
            return egoIds().contains(id);
        }

        public Option<Integer> maxThreadspinOf(String id) {
            return Option.fromNullable(egoMaxThreadspin().get(id));
        }

        public boolean hasEgoGift(String id) {
            String baseId = stripGiftEnhancement(id);
            return egoGiftIds().contains(baseId);
        }

        public boolean hasThemePack(String id) {
            return themePackIds().contains(id);
        }

        public boolean hasSeason(int version) {
            return seasons().containsKey(version);
        }

        public Set<String> startBuffIds(int version) {
            Season season = seasons().get(version);
            return season == null ? Set.of() : season.startBuffIds();
        }

        public int identityMaxLevel(int version) {
            Season season = seasons().get(version);
            if (season == null) {
                throw new IllegalArgumentException("No game data for season " + version);
            }
            return season.identityMaxLevel();
        }

        public Option<Set<String>> startGiftPool(int version, String keyword) {
            return Option.fromNullable(seasons().get(version))
                    .flatMap(season -> Option.fromNullable(season.startGiftPools().get(keyword)));
        }

        public boolean hasStartGiftKeyword(int version, String keyword) {
            Season season = seasons().get(version);
            return season != null && season.startGiftPools().containsKey(keyword);
        }

        public boolean isGiftAffordableForThemePack(String giftId, String themePackId) {
            String baseId = stripGiftEnhancement(giftId);
            List<String> themePacks = egoGiftThemePackMap().get(baseId);

            if (themePacks == null) {
                return false;
            }

            return themePacks.isEmpty() || themePacks.contains(themePackId);
        }

        private static String stripGiftEnhancement(String id) {
            Matcher matcher = GIFT_ENHANCEMENT_PATTERN.matcher(id);
            return matcher.matches() ? matcher.group(1) : id;
        }
    }

    private final GameDataLoader loader;
    private final String dataPath;

    public GameDataRegistry(
            GameDataLoader loader,
            @Value("${game.data.path:../static/data}") String dataPath) {
        this.loader = loader;
        this.dataPath = dataPath;
    }

    @MutableState
    private volatile Held held = new Held.Unloaded();

    @PostConstruct
    public void init() {
        refresh();
        if (!isPopulated()) {
            throw new IllegalStateException(
                    "Game data is empty or unreadable at '" + dataPath
                            + "'; every planner save would be rejected as an invalid id reference");
        }
    }

    public void refresh() {
        log.info("Loading game data from: {}", dataPath);

        Set<String> identityIds = loader.loadKeysFromFile(Path.of(dataPath, "identitySpecList.json"));
        Set<String> egoIds = loader.loadKeysFromFile(Path.of(dataPath, "egoSpecList.json"));
        Set<String> egoGiftIds = loader.loadKeysFromFile(Path.of(dataPath, "egoGiftSpecList.json"));
        Set<String> themePackIds = loader.loadKeysFromFile(Path.of(dataPath, "themePackList.json"));
        PlannerVersions plannerVersions = loader.loadPlannerVersions(Path.of(dataPath, PLANNER_VERSIONS_FILE));
        FloorRuleTable floorRules = loader.loadFloorRules(Path.of(dataPath, FLOOR_RULES_FILE));

        Map<Integer, Season> seasons = new HashMap<>();
        for (int version : plannerVersions.mdAvailableVersions()) {
            Path seasonDir = loader.seasonDirectory(Path.of(dataPath), version);
            Path seasonFile = seasonDir.resolve(MirrorDungeonSeason.FILE);
            MirrorDungeonSeason mirrorDungeon = loader.loadMirrorDungeonSeason(seasonFile);
            if (mirrorDungeon.version() != version) {
                throw new IllegalStateException(seasonFile + " holds version " + mirrorDungeon.version()
                        + " but sits in the directory of season " + version);
            }
            seasons.put(version, new Season(
                    loader.loadKeysFromFile(seasonDir.resolve("startBuffs.json")),
                    loader.loadStartGiftPools(seasonDir.resolve("startEgoGiftPools.json")),
                    mirrorDungeon.identityMaxLevel()));
        }

        Snapshot loaded = new Snapshot(
                identityIds,
                egoIds,
                egoGiftIds,
                themePackIds,
                seasons,
                loader.loadEgoGiftThemePackMap(Path.of(dataPath, "egoGiftSpecList.json")),
                loader.loadEgoMaxThreadspin(Path.of(dataPath, "egoSpecList.json")),
                loader.loadIdMigrations(Path.of(dataPath, ID_MIGRATIONS_FILE)),
                plannerVersions,
                floorRules);

        held = loaded;

        log.info("Game data loaded - identities: {}, egos: {}, gifts: {}, themePacks: {}, seasons: {}, giftThemePacks: {}, egoMaxThreadspin: {}, plannerVersions: {}",
                loaded.identityIds().size(), loaded.egoIds().size(), loaded.egoGiftIds().size(),
                loaded.themePackIds().size(), loaded.seasons().keySet(),
                loaded.egoGiftThemePackMap().size(), loaded.egoMaxThreadspin().size(), loaded.plannerVersions());
    }

    public boolean hasSeason(int version) {
        return switch (held) {
            case Snapshot snapshot -> snapshot.hasSeason(version);
            case Held.Unloaded unloaded -> false;
        };
    }

    public PlannerVersions plannerVersions() {
        return snapshot().plannerVersions();
    }

    public FloorRuleTable floorRules() {
        return snapshot().floorRules();
    }

    public Snapshot snapshot() {
        return switch (held) {
            case Snapshot snapshot -> snapshot;
            case Held.Unloaded unloaded -> throw new IllegalStateException("game data is not loaded");
        };
    }

    public boolean isPopulated() {
        return switch (held) {
            case Snapshot snapshot -> snapshot.isPopulated();
            case Held.Unloaded unloaded -> false;
        };
    }
}
