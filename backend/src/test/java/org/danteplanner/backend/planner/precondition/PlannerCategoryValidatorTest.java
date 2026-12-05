package org.danteplanner.backend.planner.precondition;

import org.danteplanner.backend.planner.entity.MDCategory;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.planner.exception.PlannerValidationException.ValidationError;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.Rejections.assertRejected;

class PlannerCategoryValidatorTest {

    private final PlannerCategoryValidator validator = new PlannerCategoryValidator();

    @Test
    void categoryForType_WhenTheCategoryBelongsToAnotherType_ThrowsMismatchedCategory() {
        assertRejected(() -> validator.categoryForType(PlannerType.MIRROR_DUNGEON, "RR_PLACEHOLDER")
                .orElseThrow(PlannerCategoryValidator::refused))
                .withViolation("MISMATCHED_CATEGORY")
                .isInstanceOfSatisfying(PlannerValidationException.class,
                        ex -> assertThat(ex.getOriginalCode()).isEqualTo("MISMATCHED_CATEGORY"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"XX", "20F", "5f"})
    void categoryForType_WhenAMirrorDungeonCategoryIsUnknown_ThrowsMismatchedCategory(String category) {
        assertRejected(() -> validator.categoryForType(PlannerType.MIRROR_DUNGEON, category)
                .orElseThrow(PlannerCategoryValidator::refused))
                .withViolation("MISMATCHED_CATEGORY")
                .isInstanceOfSatisfying(PlannerValidationException.class,
                        ex -> assertThat(ex.getOriginalCode()).isEqualTo("MISMATCHED_CATEGORY"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"5F", "10F", "15F", "XX"})
    void categoryForType_WhenARefractedRailwayCategoryIsUnknown_ThrowsMismatchedCategory(String category) {
        assertRejected(() -> validator.categoryForType(PlannerType.REFRACTED_RAILWAY, category)
                .orElseThrow(PlannerCategoryValidator::refused))
                .withViolation("MISMATCHED_CATEGORY")
                .isInstanceOfSatisfying(PlannerValidationException.class,
                        ex -> assertThat(ex.getOriginalMessage()).isEqualTo(
                                "Invalid category '" + category + "' for planner type REFRACTED_RAILWAY"));
    }

    @Test
    void categoryForType_WhenTheTypeAcceptsACategoryTheContentParseCannotUse_ThrowsInvalidCategoryAlone() {
        assertRejected(() -> validator.categoryForType(PlannerType.REFRACTED_RAILWAY, "RR_PLACEHOLDER")
                .orElseThrow(PlannerCategoryValidator::refused))
                .withViolation("INVALID_CATEGORY", "")
                .isInstanceOfSatisfying(PlannerValidationException.class, ex -> {
                    assertThat(ex.getOriginalCode()).isEqualTo("INVALID_CATEGORY");
                    assertThat(ex.getSubErrors()).containsExactly(
                            new ValidationError("INVALID_CATEGORY", "", "Invalid category: RR_PLACEHOLDER"));
                });
    }

    @ParameterizedTest
    @EnumSource(MDCategory.class)
    void categoryForType_WhenTheCategoryBelongsToTheType_ReturnsIt(MDCategory category) {
        assertThat(validator.categoryForType(PlannerType.MIRROR_DUNGEON, category.getValue())
                .orElseThrow(PlannerCategoryValidator::refused))
                .isEqualTo(category);
    }
}
