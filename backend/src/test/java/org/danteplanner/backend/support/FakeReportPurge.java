package org.danteplanner.backend.support;

import java.util.ArrayList;
import java.util.List;

import org.danteplanner.backend.moderation.api.PlannerReportPurge;
import org.danteplanner.backend.user.api.PurgeableAccount;

public class FakeReportPurge implements PlannerReportPurge {

    public record DeleteReportsFor(long userId) {
    }

    private final List<Object> journal;

    public FakeReportPurge() {
        this(new ArrayList<>());
    }

    public FakeReportPurge(List<Object> journal) {
        this.journal = journal;
    }

    public List<DeleteReportsFor> calls() {
        return journal.stream()
                .filter(DeleteReportsFor.class::isInstance)
                .map(DeleteReportsFor.class::cast)
                .toList();
    }

    @Override
    public void deleteReportsFor(PurgeableAccount purged) {
        journal.add(new DeleteReportsFor(purged.userId()));
    }
}
