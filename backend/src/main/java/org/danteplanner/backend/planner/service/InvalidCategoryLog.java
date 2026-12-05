package org.danteplanner.backend.planner.service;

import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.planner.precondition.PlannerCategoryValidator;
import org.danteplanner.backend.planner.precondition.PlannerCategoryValidator.CategoryRefusal;
import org.slf4j.Logger;

final class InvalidCategoryLog {

    private InvalidCategoryLog() {
    }

    static PlannerValidationException refused(Logger log, CategoryRefusal refusal) {
        PlannerValidationException exception = PlannerCategoryValidator.refused(refusal);
        switch (refusal) {
            case CategoryRefusal.Invalid invalid -> log.warn("Validation failed: {}", exception.getOriginalMessage());
            case CategoryRefusal.Mismatched mismatched -> { }
        }
        return exception;
    }
}
