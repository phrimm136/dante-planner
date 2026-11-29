package org.danteplanner.backend.planner.validation.startbuff;

import org.danteplanner.backend.planner.validation.ContentPath;
import org.danteplanner.backend.planner.validation.Positions;
import org.danteplanner.backend.planner.validation.Violation;
import org.danteplanner.backend.shared.failure.Option;

import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public final class StartBuffRules {

    private sealed interface Buff {

        Option<Long> countedBase();

        record Known(int index, long buffId) implements Buff {

            long baseId() {
                return buffId % BASE_ID_MODULUS;
            }

            @Override
            public Option<Long> countedBase() {
                return new Option.Some<>(baseId());
            }
        }

        record Unknown(int index, long buffId) implements Buff {

            @Override
            public Option<Long> countedBase() {
                return new Option.None<>();
            }
        }

        static Buff of(int index, long buffId, Set<String> seasonIds) {
            return seasonIds.contains(String.valueOf(buffId)) ? new Known(index, buffId) : new Unknown(index, buffId);
        }
    }

    private static final int BASE_ID_MODULUS = 100;
    private static final ContentPath SELECTED_BUFF_IDS = ContentPath.of("selectedBuffIds");

    private StartBuffRules() {
    }

    public static List<Violation> check(List<Long> selectedBuffIds, StartBuffSeason season) {
        Set<String> seasonIds = season.startBuffIds();
        int maxCount = baseCount(seasonIds);
        return Stream.concat(
                        selectedBuffIds.size() > maxCount
                                ? Stream.of(StartBuffViolations.tooMany(SELECTED_BUFF_IDS, selectedBuffIds.size(),
                                        maxCount))
                                : Stream.<Violation>empty(),
                        buffs(selectedBuffIds, seasonIds))
                .sorted(Violation.BY_PATH_THEN_CODE)
                .toList();
    }

    private static int baseCount(Set<String> seasonIds) {
        return (int) seasonIds.stream()
                .mapToLong(Long::parseLong)
                .map(id -> id % BASE_ID_MODULUS)
                .distinct()
                .count();
    }

    private static Stream<Violation> buffs(List<Long> buffIds, Set<String> seasonIds) {
        List<Buff> buffs = IntStream.range(0, buffIds.size())
                .mapToObj(index -> Buff.of(index, buffIds.get(index), seasonIds))
                .toList();
        List<Integer> firstIndex = Positions.firstIndexPerPosition(buffs.stream().map(Buff::countedBase).toList());
        return IntStream.range(0, buffs.size())
                .boxed()
                .flatMap(position -> switch (buffs.get(position)) {
                    case Buff.Unknown(int index, long buffId) -> Stream.of(
                            StartBuffViolations.unknownBuff(SELECTED_BUFF_IDS.index(index), SELECTED_BUFF_IDS, buffId));
                    case Buff.Known known when firstIndex.get(position) < position -> Stream.of(StartBuffViolations
                            .duplicateBaseId(SELECTED_BUFF_IDS.index(known.index()), SELECTED_BUFF_IDS, known.baseId()));
                    case Buff.Known known -> Stream.<Violation>empty();
                });
    }
}
