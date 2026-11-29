package org.danteplanner.fixture.optionalsignature.library;

import java.util.Optional;
import java.util.function.Function;

public class OptionalMapper implements Function<String, Optional<String>> {

    @Override
    public Optional<String> apply(String value) {
        return Optional.of(value);
    }
}
