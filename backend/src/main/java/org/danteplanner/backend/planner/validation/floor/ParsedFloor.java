package org.danteplanner.backend.planner.validation.floor;

import org.danteplanner.backend.shared.failure.Option;

sealed interface ParsedFloor permits ParsedFloor.Accepted, ParsedFloor.Rejected {

    Option<FloorSelection> accepted();

    FloorSelection indexed();

    record Accepted(FloorSelection floor) implements ParsedFloor {

        @Override
        public Option<FloorSelection> accepted() {
            return new Option.Some<>(floor);
        }

        @Override
        public FloorSelection indexed() {
            return floor;
        }
    }

    record Rejected(FloorSelection salvage) implements ParsedFloor {

        @Override
        public Option<FloorSelection> accepted() {
            return new Option.None<>();
        }

        @Override
        public FloorSelection indexed() {
            return salvage;
        }
    }
}
