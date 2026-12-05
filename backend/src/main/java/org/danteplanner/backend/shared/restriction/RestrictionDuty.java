package org.danteplanner.backend.shared.restriction;

import org.springframework.web.method.HandlerMethod;

import org.danteplanner.backend.shared.security.Viewer;

public sealed interface RestrictionDuty {

    String DUTY_ATTRIBUTE = RestrictionDuty.class.getName();

    record CheckDue(long userId, HandlerMethod handler) implements RestrictionDuty {
    }

    record DecisionDue(Viewer viewer, HandlerMethod handler) implements RestrictionDuty {
    }

    record Discharged() implements RestrictionDuty {
    }

    record Cleared(Clearance clearance) implements RestrictionDuty {
    }

    static RestrictionDuty of(Object handler, Viewer viewer) {
        if (!(handler instanceof HandlerMethod method)) {
            return new Discharged();
        }
        if (method.hasMethodAnnotation(Restricted.class)) {
            return switch (viewer) {
                case Viewer.Member member -> new CheckDue(member.userId(), method);
                case Viewer.Guest guest -> new Discharged();
            };
        }
        return method.hasMethodAnnotation(RestrictedByState.class) ? new DecisionDue(viewer, method) : new Discharged();
    }

    default RestrictionDuty after(Clearance clearance) {
        return switch (this) {
            case CheckDue due -> clearance instanceof Clearance.Member(long userId) && userId == due.userId()
                    ? new Cleared(clearance)
                    : due;
            case DecisionDue due -> switch (clearance) {
                case PrivateWrite privateWrite -> new Cleared(clearance);
                case Clearance.Member(long userId) -> due.viewer().is(userId) ? new Cleared(clearance) : due;
            };
            case Discharged discharged -> discharged;
            case Cleared cleared -> cleared;
        };
    }
}
