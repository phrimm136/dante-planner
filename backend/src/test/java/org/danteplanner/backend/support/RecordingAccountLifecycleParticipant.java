package org.danteplanner.backend.support;

import java.util.ArrayList;
import java.util.List;

import org.danteplanner.backend.user.api.AccountLifecycleParticipant;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;

public class RecordingAccountLifecycleParticipant implements AccountLifecycleParticipant {

    public enum Event {
        DEACTIVATED,
        REACTIVATED,
        REASSIGNED_TO_SENTINEL,
        OWNED_DATA_DELETED
    }

    public record Call(RecordingAccountLifecycleParticipant participant, Event event, Long userId,
            Long sentinelUserId) {
    }

    public record Failed(RecordingAccountLifecycleParticipant participant, Event event, Long userId,
            RuntimeException failure) {
    }

    private final List<Object> journal;
    private final ScriptedFailures<Event> failures =
            new ScriptedFailures<>(RecordingAccountLifecycleParticipant.class.getSimpleName(), Event.class);

    public RecordingAccountLifecycleParticipant() {
        this(new ArrayList<>());
    }

    public RecordingAccountLifecycleParticipant(List<Object> journal) {
        this.journal = journal;
    }

    public void failNext(Event event, RuntimeException failure) {
        failures.failNext(event, failure);
    }

    @SuppressWarnings("ReferenceEquality")
    public List<Failed> failed() {
        return journal.stream()
                .filter(Failed.class::isInstance)
                .map(Failed.class::cast)
                .filter(failed -> failed.participant() == this)
                .toList();
    }

    @SuppressWarnings("ReferenceEquality")
    public List<Call> calls() {
        return journal.stream()
                .filter(Call.class::isInstance)
                .map(Call.class::cast)
                .filter(call -> call.participant() == this)
                .toList();
    }

    @Override
    public void accountDeactivated(OwnedAccount account) {
        record(Event.DEACTIVATED, account.userId(), null);
    }

    @Override
    public void accountReactivated(DeactivatedAccount account) {
        record(Event.REACTIVATED, account.userId(), null);
    }

    @Override
    public void reassignToSentinel(PurgeableAccount account, Long sentinelUserId) {
        record(Event.REASSIGNED_TO_SENTINEL, account.userId(), sentinelUserId);
    }

    @Override
    public void deleteOwnedData(PurgeableAccount account) {
        record(Event.OWNED_DATA_DELETED, account.userId(), null);
    }

    private void record(Event event, Long userId, Long sentinelUserId) {
        failures.throwIfScripted(event, failure -> journal.add(new Failed(this, event, userId, failure)));
        journal.add(new Call(this, event, userId, sentinelUserId));
    }
}
