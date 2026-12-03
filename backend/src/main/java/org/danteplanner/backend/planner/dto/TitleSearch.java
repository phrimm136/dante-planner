package org.danteplanner.backend.planner.dto;

import org.danteplanner.backend.shared.util.PlannerConstants;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

public sealed interface TitleSearch {

    record Searchable(String booleanExpression) implements TitleSearch {
    }

    record Unsearchable() implements TitleSearch {
    }

    static TitleSearch parse(String rawQuery) {
        String separated = rawQuery.codePoints()
                .map(codePoint -> isWordCodePoint(codePoint) ? codePoint : ' ')
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString();
        List<String> words = List.copyOf(Arrays.stream(separated.split(" +"))
                .filter(word -> word.codePointCount(0, word.length()) >= PlannerConstants.TITLE_SEARCH_TOKEN_SIZE)
                .map(TitleSearch::withinPhraseLimit)
                .collect(Collectors.toMap(word -> word.toLowerCase(Locale.ROOT), word -> word,
                        (first, repeated) -> first, LinkedHashMap::new))
                .values());
        return words.isEmpty()
                ? new Unsearchable()
                : new Searchable(words.stream()
                        .map(word -> "+\"" + word + "\"")
                        .collect(Collectors.joining(" ")));
    }

    private static String withinPhraseLimit(String word) {
        return word.codePointCount(0, word.length()) > PlannerConstants.TITLE_SEARCH_PHRASE_MAX_CODE_POINTS
                ? word.substring(0, word.offsetByCodePoints(0, PlannerConstants.TITLE_SEARCH_PHRASE_MAX_CODE_POINTS))
                : word;
    }

    private static boolean isWordCodePoint(int codePoint) {
        return Character.isBmpCodePoint(codePoint)
                && (Character.isLetterOrDigit(codePoint) || codePoint == '_');
    }
}
