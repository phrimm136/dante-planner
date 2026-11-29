package org.danteplanner.fixture.optionalsignature.converter;

import java.util.Optional;

public final class Converter {

    private Converter() {
    }

    public static String from(Optional<String> value) {
        return value.orElse("");
    }

    public static String from(Optional<String> value, String fallback) {
        return value.orElse(fallback);
    }

    public static String to(Optional<String> value) {
        return value.orElse("");
    }
}
