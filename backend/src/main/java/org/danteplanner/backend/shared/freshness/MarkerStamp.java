package org.danteplanner.backend.shared.freshness;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.danteplanner.backend.shared.failure.OnUndeclared;
import org.danteplanner.backend.shared.gtid.GtidWriteCapture;

public class MarkerStamp {

    public static final String UNDECLARED_COUNTER = "freshness.marker.undeclared";
    public static final String UNDECLARED_MESSAGE =
            "a window committed a write and declared no freshness scope: call FreshnessDeclarations.declare(...) "
                    + "or declareNone(reason) in the service that wrote";

    private final GtidWriteCapture writeCapture;
    private final MarkerStore markerStore;
    private final Counter undeclared;
    private final OnUndeclared onUndeclared;

    public MarkerStamp(GtidWriteCapture writeCapture, MarkerStore markerStore, MeterRegistry meterRegistry,
            OnUndeclared onUndeclared) {
        this.writeCapture = writeCapture;
        this.markerStore = markerStore;
        this.undeclared = Counter.builder(UNDECLARED_COUNTER).register(meterRegistry);
        this.onUndeclared = onUndeclared;
    }

    public void stamp() {
        switch (writeCapture.takeCapture()) {
            case GtidWriteCapture.CaptureOutcome.Taken taken -> stamp(taken.gtidSet());
            case GtidWriteCapture.CaptureOutcome.NothingCaptured nothing -> { }
        }
    }

    private void stamp(String gtidSet) {
        switch (FreshnessDeclarations.declaration()) {
            case FreshnessDeclaration.Scopes scopes -> markerStore.raise(scopes.scopes(), gtidSet);
            case FreshnessDeclaration.None none -> {
            }
            case FreshnessDeclaration.Undeclared nothingDeclared -> judgeUndeclared();
        }
    }

    private void judgeUndeclared() {
        switch (onUndeclared) {
            case FAIL -> throw new IllegalStateException(UNDECLARED_MESSAGE);
            case COUNT -> undeclared.increment();
        }
    }
}
