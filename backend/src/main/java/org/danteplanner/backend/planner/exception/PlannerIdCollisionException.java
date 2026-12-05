package org.danteplanner.backend.planner.exception;

import java.util.UUID;

import lombok.Getter;

import org.danteplanner.backend.shared.exception.DomainException;
import org.danteplanner.backend.shared.exception.ErrorKind;

@Getter
public class PlannerIdCollisionException extends DomainException {

    private final UUID plannerId;

    public PlannerIdCollisionException(UUID plannerId) {
        super(ErrorKind.CONFLICT, "UUID_COLLISION", "Plan ID already exists. Please retry with a new ID.");
        this.plannerId = plannerId;
    }
}
