package org.danteplanner.backend.planner.validation;

import tools.jackson.databind.JsonNode;
import org.danteplanner.backend.planner.entity.PlannerKeywords;
import org.danteplanner.backend.planner.gamedata.Stage;
import org.danteplanner.backend.shared.failure.Option;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

record DocumentChecks(int maxContentSizeBytes, int maxNoteSizeBytes) {

    private static final String SELECTED_KEYWORDS = "selectedKeywords";
    private static final String SECTION_NOTES = "sectionNotes";
    private static final ContentPath SELECTED_KEYWORDS_PATH = ContentPath.of(SELECTED_KEYWORDS);

    static Option<Violation> emptiness(String content) {
        return content == null || content.isBlank()
                ? new Option.Some<>(
                        new Violation(ErrorCode.EMPTY_CONTENT, ContentPath.root(), "Content is empty or null"))
                : new Option.None<>();
    }

    static Violation malformed(String detail) {
        return new Violation(ErrorCode.MALFORMED_JSON, ContentPath.root(), String.format("Malformed JSON: %s", detail));
    }

    Option<Violation> contentSize(JsonNode parsed) {
        int size = canonicalSize(parsed);
        return size > maxContentSizeBytes
                ? new Option.Some<>(sizeExceeded(ContentPath.root(), "Content", size, maxContentSizeBytes))
                : new Option.None<>();
    }

    static Option<Violation> objectRoot(JsonNode parsed) {
        return switch (parsed.getNodeType()) {
            case OBJECT -> new Option.None<>();
            default -> new Option.Some<>(malformed("root element is not an object"));
        };
    }

    Option<Violation> noteSize(Map<String, JsonNode> sectionNotes) {
        return Option.from(sectionNotes.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(note -> noteSize(note.getKey(), note.getValue()))
                .flatMap(Option::stream)
                .findFirst());
    }

    static List<Violation> selectedKeywords(List<String> keywords, Stage stage) {
        return switch (stage) {
            case PUBLISH -> unknownKeywords(keywords);
            case DRAFT, INDEX -> List.of();
        };
    }

    private static List<Violation> unknownKeywords(List<String> keywords) {
        return IntStream.range(0, keywords.size())
                .filter(index -> !PlannerKeywords.isKnown(keywords.get(index)))
                .mapToObj(index -> Violation.unknownValue(ErrorCode.UNKNOWN_KEYWORD,
                        SELECTED_KEYWORDS_PATH.index(index), SELECTED_KEYWORDS, keywords.get(index)))
                .toList();
    }

    private Option<Violation> noteSize(String sectionKey, JsonNode note) {
        int size = canonicalSize(note);
        return size > maxNoteSizeBytes
                ? new Option.Some<>(sizeExceeded(ContentPath.of(SECTION_NOTES).key(sectionKey),
                        String.format("Note '%s'", sectionKey), size, maxNoteSizeBytes))
                : new Option.None<>();
    }

    private static Violation sizeExceeded(ContentPath path, String subject, int size, int limit) {
        return new Violation(ErrorCode.SIZE_EXCEEDED, path,
                String.format("%s size %d exceeds limit %d", subject, size, limit));
    }

    private static int canonicalSize(JsonNode node) {
        return node.toString().getBytes(StandardCharsets.UTF_8).length;
    }
}
