package org.danteplanner.backend.planner.repository;

import java.util.Objects;
import java.util.UUID;

import org.danteplanner.backend.shared.failure.Parsed;
import org.danteplanner.backend.shared.lock.LockOrder.Binding;
import org.danteplanner.backend.shared.lock.LockOrder.Witness;

@Parsed
public final class LockedPlanner {

    private final Binding binding;

    private final UUID id;

    private LockedPlanner(Binding binding, UUID id) {
        this.binding = binding;
        this.id = id;
    }

    public static LockedPlanner of(Witness witness, UUID id) {
        return new LockedPlanner(witness.binding(), witness.planner(id).id());
    }

    static LockedPlanner ownedBy(Witness witness, long ownerId, UUID id) {
        witness.plannersOf(ownerId);
        return new LockedPlanner(witness.binding(), id);
    }

    public UUID id() {
        return binding.live(id);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof LockedPlanner locked && locked.binding == binding && locked.id.equals(id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(System.identityHashCode(binding), id);
    }

    @Override
    public String toString() {
        return "LockedPlanner[id=" + id + "]";
    }
}
