package org.danteplanner.backend.planner.searchindex;

import org.danteplanner.backend.planner.dto.TitleSearch;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TitleSearchTest {

    private static Stream<Arguments> literalTable() {
        return Stream.of(
                Arguments.of("bleed team", new TitleSearch.Searchable("+\"bleed\" +\"team\"")),
                Arguments.of("team bleed", new TitleSearch.Searchable("+\"team\" +\"bleed\"")),
                Arguments.of("Bleed bleed BLEED", new TitleSearch.Searchable("+\"Bleed\"")),
                Arguments.of("sinking is", new TitleSearch.Searchable("+\"sinking\" +\"is\"")),
                Arguments.of("air", new TitleSearch.Searchable("+\"air\"")),
                Arguments.of("AI", new TitleSearch.Searchable("+\"AI\"")),
                Arguments.of("덱 공략", new TitleSearch.Searchable("+\"공략\"")),
                Arguments.of("eed -team", new TitleSearch.Searchable("+\"eed\" +\"team\"")),
                Arguments.of("\"eed", new TitleSearch.Searchable("+\"eed\"")),
                Arguments.of("W-Corp", new TitleSearch.Searchable("+\"Corp\"")),
                Arguments.of("T_T", new TitleSearch.Searchable("+\"T_T\"")),
                Arguments.of("foo_bar", new TitleSearch.Searchable("+\"foo_bar\"")),
                Arguments.of("burn🔥team", new TitleSearch.Searchable("+\"burn\" +\"team\"")),
                Arguments.of("İstanbul", new TitleSearch.Searchable("+\"İstanbul\"")),
                Arguments.of("b".repeat(129), new TitleSearch.Searchable("+\"" + "b".repeat(129) + "\"")),
                Arguments.of("b".repeat(130), new TitleSearch.Searchable("+\"" + "b".repeat(129) + "\"")),
                Arguments.of("b".repeat(200), new TitleSearch.Searchable("+\"" + "b".repeat(129) + "\"")),
                Arguments.of("a".repeat(130) + " team",
                        new TitleSearch.Searchable("+\"" + "a".repeat(129) + "\" +\"team\"")),
                Arguments.of("e", new TitleSearch.Unsearchable()),
                Arguments.of("x y", new TitleSearch.Unsearchable()),
                Arguments.of("x-y", new TitleSearch.Unsearchable()),
                Arguments.of("C++", new TitleSearch.Unsearchable()),
                Arguments.of("a-b", new TitleSearch.Unsearchable()),
                Arguments.of("b/c", new TitleSearch.Unsearchable()),
                Arguments.of("🔥", new TitleSearch.Unsearchable()),
                Arguments.of("🔥🔥", new TitleSearch.Unsearchable()),
                Arguments.of("_", new TitleSearch.Unsearchable()),
                Arguments.of("\"", new TitleSearch.Unsearchable()));
    }

    @ParameterizedTest
    @MethodSource("literalTable")
    void parse_WhenGivenARowOfTheLiteralTable_AnswersItsResult(String rawQuery, TitleSearch expected) {
        assertThat(TitleSearch.parse(rawQuery)).isEqualTo(expected);
    }
}
