package org.danteplanner.backend.shared.restriction;

public sealed interface Clearance permits Clearance.Member, PrivateWrite {

    record Member(long userId) implements Clearance {
    }
}
