package org.danteplanner.backend.planner.validation;

public sealed interface ContentRefusal permits ContentVerdict.Refused, ContentVerdict.Rejected {
}
