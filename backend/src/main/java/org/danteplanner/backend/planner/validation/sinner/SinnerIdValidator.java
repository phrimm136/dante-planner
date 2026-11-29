package org.danteplanner.backend.planner.validation.sinner;

import org.danteplanner.backend.shared.failure.Option;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

@Component
public class SinnerIdValidator {

    // Identity: 1 + sinner (01-12) + identity index (2+ digits)
    private static final Pattern IDENTITY_PATTERN = Pattern.compile("^1(0[1-9]|1[0-2])\\d{2,}$");

    // EGO: 2 + sinner (01-12) + EGO index (2+ digits)
    private static final Pattern EGO_PATTERN = Pattern.compile("^2(0[1-9]|1[0-2])\\d{2,}$");

    /**
     * Equipment keys are 1-indexed ("1"-"12"), zero-padded here to match the
     * 2-digit sinner index embedded in the ID.
     */
    public boolean validateMatch(String equipmentKey, String entityId) {
        String normalizedKey = equipmentKey.length() == 1
                ? "0" + equipmentKey
                : equipmentKey;

        return extractSinnerIndex(entityId).fold(normalizedKey::equals, () -> false);
    }

    private Option<String> extractSinnerIndex(String id) {
        if (id == null || id.length() < 4) {
            return new Option.None<>();
        }

        if (IDENTITY_PATTERN.matcher(id).matches() || EGO_PATTERN.matcher(id).matches()) {
            return new Option.Some<>(id.substring(1, 3));
        }

        return new Option.None<>();
    }
}
