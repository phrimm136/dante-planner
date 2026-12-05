package org.danteplanner.backend.planner.precondition;

import java.util.List;
import java.util.function.Function;

import com.google.errorprone.annotations.CheckReturnValue;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.failure.Result;
import org.jspecify.annotations.Nullable;
import org.danteplanner.backend.planner.gamedata.PlannerVersions;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@CheckReturnValue
public class ContentVersionValidator {

    private static final String INVALID_CONTENT_VERSION = "INVALID_CONTENT_VERSION";
    private static final String CONTENT_VERSION_REQUIRED = "CONTENT_VERSION_REQUIRED";

    private record VersionRule(Function<PlannerVersions, List<Integer>> forCreate, String displayName) {}

    private static final VersionRule MIRROR_DUNGEON =
            new VersionRule(versions -> List.of(versions.mdCurrentVersion()), "Mirror Dungeon");
    private static final VersionRule REFRACTED_RAILWAY =
            new VersionRule(PlannerVersions::rrAvailableVersions, "Refracted Railway");

    private static VersionRule ruleFor(PlannerType plannerType) {
        return switch (plannerType) {
            case MIRROR_DUNGEON -> MIRROR_DUNGEON;
            case REFRACTED_RAILWAY -> REFRACTED_RAILWAY;
        };
    }

    public Result<CreatableVersion, VersionRefusal> creatableVersion(PlannerType plannerType,
            @Nullable Integer contentVersion, PlannerVersions versions) {
        VersionRule rule = ruleFor(plannerType);
        return CreatableVersion.parse(plannerType, contentVersion, rule.displayName(),
                rule.forCreate().apply(versions));
    }

    public static PlannerValidationException refused(VersionRefusal refusal) {
        return switch (refusal) {
            case VersionRefusal.Missing missing -> {
                log.warn("Validation failed: content version is null");
                yield new PlannerValidationException(CONTENT_VERSION_REQUIRED, "Content version is required");
            }
            case VersionRefusal.NotCreatable(String displayName, int named, List<Integer> accepted) -> {
                log.warn("Validation failed: {} create version {} not in {}", displayName, named, accepted);
                yield new PlannerValidationException(INVALID_CONTENT_VERSION,
                        "Invalid content version for " + displayName);
            }
        };
    }

    public sealed interface VersionRefusal {

        record Missing() implements VersionRefusal {
        }

        record NotCreatable(String displayName, int named, List<Integer> accepted) implements VersionRefusal {

            public NotCreatable {
                accepted = List.copyOf(accepted);
            }
        }
    }

    @Parsed
    public record CreatableVersion(PlannerType plannerType, int value) {

        private static Result<CreatableVersion, VersionRefusal> parse(PlannerType plannerType,
                @Nullable Integer contentVersion, String displayName, List<Integer> accepted) {
            if (contentVersion == null) {
                return Result.err(new VersionRefusal.Missing());
            }
            return accepted.contains(contentVersion)
                    ? Result.ok(new CreatableVersion(plannerType, contentVersion))
                    : Result.err(new VersionRefusal.NotCreatable(displayName, contentVersion, accepted));
        }
    }
}
