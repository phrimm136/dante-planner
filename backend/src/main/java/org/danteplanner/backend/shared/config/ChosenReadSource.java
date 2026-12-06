package org.danteplanner.backend.shared.config;

import org.danteplanner.backend.shared.MutableState;
import org.danteplanner.backend.shared.failure.Option;

public final class ChosenReadSource {

    @MutableState
    private static final ThreadLocal<Option<ReadSourceSelector.Source>> CHOSEN =
            ThreadLocal.withInitial(Option.None::new);

    private ChosenReadSource() {
    }

    public static void record(ReadSourceSelector.Source source) {
        CHOSEN.set(new Option.Some<>(recordedDecision(CHOSEN.get(), source)));
    }

    static ReadSourceSelector.Source recordedDecision(Option<ReadSourceSelector.Source> chosen,
            ReadSourceSelector.Source candidate) {
        return switch (chosen) {
            case Option.Some<ReadSourceSelector.Source>(ReadSourceSelector.Source kept)
                    when kept.authority() == ReadSourceSelector.Authority.PRIMARY
                            && candidate.authority() == ReadSourceSelector.Authority.REPLICA -> candidate;
            case Option.Some<ReadSourceSelector.Source>(ReadSourceSelector.Source kept) -> kept;
            case Option.None<ReadSourceSelector.Source> none -> candidate;
        };
    }

    public static Option<ReadSourceSelector.Source> source() {
        return CHOSEN.get();
    }

    public static void clear() {
        CHOSEN.remove();
    }
}
