package org.danteplanner.backend.planner.repository;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.lock.LockOrder.Binding;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;

@Parsed
public final class LockedPlanners<L> {

    private final Binding binding;

    private final long ownerId;

    private final List<LockedPlanner> planners;

    private LockedPlanners(Binding binding, long ownerId, List<LockedPlanner> planners) {
        this.binding = binding;
        this.ownerId = ownerId;
        this.planners = List.copyOf(planners);
    }

    public static <L> LockedPlanners<L> of(Witness witness, long ownerId, List<UUID> ids) {
        return new LockedPlanners<>(witness.binding(), witness.plannersOf(ownerId).userId(),
                ids.stream().map(id -> LockedPlanner.ownedBy(witness, ownerId, id)).toList());
    }

    public long ownerId() {
        return binding.live(ownerId);
    }

    public List<LockedPlanner> planners() {
        return binding.live(planners);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof LockedPlanners<?> locked && locked.binding == binding && locked.ownerId == ownerId
                && locked.planners.equals(planners);
    }

    @Override
    public int hashCode() {
        return Objects.hash(System.identityHashCode(binding), ownerId, planners);
    }

    @Override
    public String toString() {
        return "LockedPlanners[ownerId=" + ownerId + ", planners=" + planners + "]";
    }
}
