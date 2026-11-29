package org.danteplanner.fixture.optionalsignature.converter;

import java.util.Optional;

public final class Stranger {

    private Stranger() {
    }

    public static String from(Optional<String> value) {
        return value.orElse("");
    }
}
