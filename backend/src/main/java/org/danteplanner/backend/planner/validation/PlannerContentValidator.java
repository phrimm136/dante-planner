package org.danteplanner.backend.planner.validation;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.google.errorprone.annotations.CheckReturnValue;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.entity.Publication;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.planner.gamedata.GameDataRegistry;
import org.danteplanner.backend.planner.gamedata.IdentityLevels;
import org.danteplanner.backend.planner.validation.ego.EgoRules;
import org.danteplanner.backend.planner.validation.egogift.EgoGiftRules;
import org.danteplanner.backend.planner.validation.floor.Admission;
import org.danteplanner.backend.planner.validation.floor.FloorBoundary;
import org.danteplanner.backend.planner.validation.floor.FloorReferenceData;
import org.danteplanner.backend.planner.validation.floor.FloorReferences;
import org.danteplanner.backend.planner.validation.floor.FloorRules;
import org.danteplanner.backend.planner.gamedata.Stage;
import org.danteplanner.backend.planner.validation.identity.IdentityRules;
import org.danteplanner.backend.planner.validation.sinner.DeploymentOrder;
import org.danteplanner.backend.planner.validation.sinner.SinnerIdValidator;
import org.danteplanner.backend.planner.validation.skill.SkillRules;
import org.danteplanner.backend.planner.validation.startbuff.StartBuffRules;
import org.danteplanner.backend.planner.validation.startgift.StartGiftRules;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.Result;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

@Component
@Slf4j
@CheckReturnValue
public class PlannerContentValidator {

    private record Normalized(String content, JsonNode parsed, JsonNode root) {

        PlannerDocument document(PlannerContent tree) {
            return root.equals(parsed)
                    ? new PlannerDocument(content, PlannerDocument.Form.AS_STORED, tree)
                    : new PlannerDocument(root.toString(), PlannerDocument.Form.MIGRATED, tree);
        }
    }

    private final ObjectMapper objectMapper;
    private final DocumentChecks document;
    private final GameDataRegistry gameDataRegistry;
    private final SinnerIdValidator sinnerIdValidator;
    private final FloorRules floorRules;
    private final ContentSchema schema = ContentSchema.planner();

    public PlannerContentValidator(
            ObjectMapper objectMapper,
            @Value("${planner.validation.max-content-size}") int maxContentSizeBytes,
            @Value("${planner.validation.max-note-size}") int maxNoteSizeBytes,
            GameDataRegistry gameDataRegistry,
            SinnerIdValidator sinnerIdValidator,
            FloorRules floorRules) {
        this.objectMapper = objectMapper;
        this.document = new DocumentChecks(maxContentSizeBytes, maxNoteSizeBytes);
        this.gameDataRegistry = gameDataRegistry;
        this.sinnerIdValidator = sinnerIdValidator;
        this.floorRules = floorRules;
    }

    public Result<PlannerDocument, ContentRefusal> parse(String raw, MDCategory category, Season season, Stage stage) {
        return outcome(check(raw, category, season, stage, season.data()));
    }

    public PlannerDocument reparseForCategory(String stored, MDCategory category, Stage stage) {
        return outcome(checkFloorRules(stored, category, stage, gameDataRegistry.snapshot()))
                .orElseThrow(PlannerContentValidator::refused);
    }

    public GameDataRegistry.Snapshot gameData() {
        return gameDataRegistry.snapshot();
    }

    public Season season(int version) {
        return seasonIn(gameDataRegistry.snapshot(), version).orElseThrow(PlannerContentValidator::refused);
    }

    public static Result<Season, ContentRefusal> seasonIn(GameDataRegistry.Snapshot data, int version) {
        return data.hasSeason(version)
                ? Result.ok(new Season(data, version))
                : Result.err(new ContentVerdict.Refused(unknownVersion(version)));
    }

    public Stage stageOf(Publication publication) {
        return switch (publication) {
            case Publication.Published published -> Stage.PUBLISH;
            case Publication.Draft draft -> Stage.DRAFT;
            case Publication.Unpublished unpublished -> Stage.DRAFT;
        };
    }

    public static PlannerValidationException refused(ContentRefusal refusal) {
        return switch (refusal) {
            case ContentVerdict.Refused refused -> {
                log.warn("Validation failed: {}", refused.violation().message());
                yield PlannerValidationException.refusing(refused);
            }
            case ContentVerdict.Rejected rejected -> {
                rejected.violations().forEach(violation ->
                        log.warn("Validation failed at {}: {}", violation.path().render(), violation.message()));
                yield PlannerValidationException.rejecting(rejected);
            }
        };
    }

    private static Result<PlannerDocument, ContentRefusal> outcome(ContentVerdict verdict) {
        return switch (verdict) {
            case ContentVerdict.Accepted accepted -> Result.ok(accepted.document());
            case ContentVerdict.Refused refused -> Result.err(refused);
            case ContentVerdict.Rejected rejected -> Result.err(rejected);
        };
    }

    private ContentVerdict check(String content, MDCategory category, Season season, Stage stage,
                                 GameDataRegistry.Snapshot data) {
        return DocumentChecks.emptiness(content).fold(ContentVerdict.Refused::new,
                () -> switch (ContentJson.parse(objectMapper, content)) {
                    case ContentJson.Malformed malformed ->
                            new ContentVerdict.Refused(DocumentChecks.malformed(malformed.detail()));
                    case ContentJson.Tree tree -> checkParsed(content, tree.root(), category, season, stage, data);
                });
    }

    private ContentVerdict checkParsed(String content, JsonNode parsed, MDCategory category, Season season,
                                       Stage stage, GameDataRegistry.Snapshot data) {
        return document.contentSize(parsed).fold(ContentVerdict.Refused::new,
                () -> DocumentChecks.objectRoot(parsed).fold(ContentVerdict.Refused::new,
                        () -> checkShape(clipped(normalized(content, parsed, data), season), category, data,
                                tree -> document.noteSize(tree.sectionNotes()),
                                tree -> contentViolations(tree, season, stage, data))));
    }

    private ContentVerdict checkFloorRules(String content, MDCategory category, Stage stage,
                                           GameDataRegistry.Snapshot data) {
        return switch (ContentJson.parse(objectMapper, content)) {
            case ContentJson.Malformed malformed ->
                    new ContentVerdict.Refused(DocumentChecks.malformed(malformed.detail()));
            case ContentJson.Tree tree -> checkShape(normalized(content, tree.root(), data), category, data,
                    admitted -> new Option.None<>(),
                    admitted -> admission(admitted.floorSelections().parsed(), stage));
        };
    }

    private ContentVerdict checkShape(Normalized normalized, MDCategory category, GameDataRegistry.Snapshot data,
                                      Function<PlannerContent, Option<Violation>> refusal,
                                      Function<PlannerContent, List<Violation>> rules) {
        List<Violation> shape = schema.violations(normalized.root());
        if (!shape.isEmpty()) {
            return new ContentVerdict.Rejected(shape);
        }
        PlannerContent tree = ContentJson.bind(objectMapper, normalized.root(),
                data.floorRules().layout(category));
        return refusal.apply(tree).fold(ContentVerdict.Refused::new, () -> {
            List<Violation> violations = rules.apply(tree);
            return violations.isEmpty()
                    ? new ContentVerdict.Accepted(normalized.document(tree))
                    : new ContentVerdict.Rejected(violations);
        });
    }

    private static Normalized normalized(String content, JsonNode parsed, GameDataRegistry.Snapshot data) {
        return new Normalized(content, parsed, data.idMigrations().normalize(parsed));
    }

    private static Normalized clipped(Normalized normalized, Season season) {
        return new Normalized(normalized.content(), normalized.parsed(),
                IdentityLevels.clip(normalized.root(), season.identityMaxLevel()));
    }

    private List<Violation> contentViolations(PlannerContent tree, Season season, Stage stage,
                                              GameDataRegistry.Snapshot data) {
        FloorBoundary.Parsed floors = tree.floorSelections().parsed();
        RegistryReferences references = new RegistryReferences(data, sinnerIdValidator);
        return Stream.of(
                        DocumentChecks.selectedKeywords(tree.selectedKeywords(), stage),
                        IdentityRules.check(tree.identities(), references, season.identityMaxLevel()),
                        EgoRules.check(tree.egos(), references),
                        DeploymentOrder.check(tree.deploymentOrder()),
                        SkillRules.check(tree.skillEAState()),
                        EgoGiftRules.check(tree.observationGiftIds(), tree.comprehensiveGiftIds(), references),
                        admission(floors, stage),
                        FloorReferences.check(floors, FloorReferenceData.of(data)),
                        StartBuffRules.check(tree.selectedBuffIds(), season),
                        StartGiftRules.check(Option.fromNullable(tree.selectedGiftKeyword()), tree.selectedGiftIds(),
                                references, season))
                .flatMap(List::stream)
                .sorted(Violation.BY_PATH_THEN_CODE)
                .toList();
    }

    private List<Violation> admission(FloorBoundary.Parsed floors, Stage stage) {
        return switch (floorRules.admit(floors, stage)) {
            case Admission.Admitted admitted -> admitted.boundaryViolations();
            case Admission.Rejected rejected -> rejected.violations();
        };
    }

    private static Violation unknownVersion(int version) {
        return new Violation(ErrorCode.UNKNOWN_VERSION, ContentPath.root(),
                String.format("No game data for content version %d", version));
    }
}
