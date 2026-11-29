package org.danteplanner.backend.planner.validation;

import org.danteplanner.backend.planner.entity.PlannerKeywords;

import java.util.Set;

public final class PlannerDocument {

    public enum Form {
        AS_STORED,
        MIGRATED
    }

    private final String json;
    private final Form form;
    private final PlannerContent content;

    PlannerDocument(String json, Form form, PlannerContent content) {
        this.json = json;
        this.form = form;
        this.content = content;
    }

    public String json() {
        return json;
    }

    public Form form() {
        return form;
    }

    public PlannerContent content() {
        return content;
    }

    public Set<String> keywords() {
        return PlannerKeywords.fromSelection(content.selectedKeywords()).asSet();
    }
}
