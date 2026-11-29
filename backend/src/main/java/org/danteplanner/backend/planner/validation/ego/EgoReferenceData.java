package org.danteplanner.backend.planner.validation.ego;

import org.danteplanner.backend.shared.failure.Option;

public interface EgoReferenceData {

    boolean hasEgo(String egoId);

    boolean belongsToSinner(String sinnerKey, String entityId);

    Option<Integer> maxThreadspin(String egoId);
}
