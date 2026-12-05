package org.danteplanner.backend.planner.precondition;

import com.google.errorprone.annotations.CheckReturnValue;
import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.planner.entity.RRCategory;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.planner.validation.ContentPath;
import org.danteplanner.backend.planner.validation.ContentVerdict;
import org.danteplanner.backend.planner.validation.ErrorCode;
import org.danteplanner.backend.planner.validation.Violation;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.shared.failure.Result;
import org.springframework.stereotype.Component;

import java.util.Arrays;

@Component
@CheckReturnValue
public class PlannerCategoryValidator {

    public Result<MDCategory, CategoryRefusal> categoryForType(PlannerType plannerType, String category) {
        return switch (plannerType) {
            case MIRROR_DUNGEON -> Option.from(Arrays.stream(MDCategory.values())
                            .filter(known -> known.getValue().equals(category))
                            .findFirst())
                    .okOr(() -> new CategoryRefusal.Mismatched(plannerType, category));
            case REFRACTED_RAILWAY -> Result.err(RRCategory.isValid(category)
                    ? new CategoryRefusal.Invalid(category)
                    : new CategoryRefusal.Mismatched(plannerType, category));
        };
    }

    public static PlannerValidationException refused(CategoryRefusal refusal) {
        return switch (refusal) {
            case CategoryRefusal.Mismatched(PlannerType plannerType, String category) ->
                    new PlannerValidationException(ErrorCode.MISMATCHED_CATEGORY.getCode(),
                            "Invalid category '" + category + "' for planner type " + plannerType);
            case CategoryRefusal.Invalid(String category) ->
                    PlannerValidationException.refusing(new ContentVerdict.Refused(
                            new Violation(ErrorCode.INVALID_CATEGORY, ContentPath.root(),
                                    String.format("Invalid category: %s", category))));
        };
    }

    public sealed interface CategoryRefusal {

        record Mismatched(PlannerType plannerType, String category) implements CategoryRefusal {
        }

        record Invalid(String category) implements CategoryRefusal {
        }
    }
}
