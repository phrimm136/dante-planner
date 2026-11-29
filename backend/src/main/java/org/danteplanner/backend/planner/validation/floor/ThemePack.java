package org.danteplanner.backend.planner.validation.floor;

import org.danteplanner.backend.shared.failure.Option;

public sealed interface ThemePack permits ThemePack.None, ThemePack.Chosen {

    static ThemePack none() {
        return new None();
    }

    static ThemePack chosen(String id) {
        return new Chosen(id);
    }

    Option<String> chosenId();

    record None() implements ThemePack {

        @Override
        public Option<String> chosenId() {
            return new Option.None<>();
        }
    }

    record Chosen(String id) implements ThemePack {

        public Chosen {
            if (id.isEmpty()) {
                throw new IllegalArgumentException("a chosen theme pack id is never empty");
            }
        }

        @Override
        public Option<String> chosenId() {
            return new Option.Some<>(id);
        }
    }
}
