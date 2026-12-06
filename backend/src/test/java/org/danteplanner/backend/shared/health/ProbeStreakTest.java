package org.danteplanner.backend.shared.health;

import java.util.ArrayList;
import java.util.List;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

class ProbeStreakTest {

    private static final int THRESHOLD = 3;
    private static final int MANY = 10;
    private static final ReplyOutcome ANSWERED = ReplyOutcome.ANSWERED;
    private static final ReplyOutcome SILENT = ReplyOutcome.SILENT;

    private ProbeStreak streak = new ProbeStreak(THRESHOLD);

    private List<ProbeStreak.Transition> after(ReplyOutcome answered, int times) {
        List<ProbeStreak.Transition> transitions = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            transitions.add(after(answered));
        }
        return transitions;
    }

    private ProbeStreak.Transition after(ReplyOutcome answered) {
        ProbeStreak.Step step = streak.after(answered, streak.impliedState());
        streak = step.next();
        return step.transition();
    }

    private ProbeStreak.Transition atStartup(ReplyOutcome answered) {
        ProbeStreak.Step step = streak.atStartup(answered);
        streak = step.next();
        return step.transition();
    }

    @Test
    void after_WhenFailuresReachTheThreshold_OpensExactlyAtTheThresholdAndNotBefore() {
        assertThat(after(SILENT, THRESHOLD)).containsExactly(
                ProbeStreak.Transition.NONE, ProbeStreak.Transition.NONE, ProbeStreak.Transition.OPEN);
    }

    @Test
    void after_WhenASuccessFallsBetweenFailures_RestartsTheCount() {
        after(SILENT, THRESHOLD - 1);
        after(ANSWERED);

        assertThat(after(SILENT, THRESHOLD - 1)).containsOnly(ProbeStreak.Transition.NONE);
        assertThat(after(SILENT)).isEqualTo(ProbeStreak.Transition.OPEN);
    }

    @Test
    void after_WhenOpenAndASuccessArrives_Closes() {
        after(SILENT, THRESHOLD);

        assertThat(after(ANSWERED)).isEqualTo(ProbeStreak.Transition.CLOSE);
    }

    @Test
    void after_WhenOpenAndFailuresContinue_ReturnsNoFurtherTransition() {
        after(SILENT, THRESHOLD);

        assertThat(after(SILENT, MANY)).containsOnly(ProbeStreak.Transition.NONE);
    }

    @Test
    void after_WhenClosedAndSuccessesContinue_ReturnsNoTransition() {
        assertThat(after(ANSWERED, MANY)).containsOnly(ProbeStreak.Transition.NONE);
    }

    @Test
    void after_WhenClosedAgainAfterAnOutage_NeedsTheFullThresholdToReopen() {
        after(SILENT, THRESHOLD);
        after(ANSWERED);

        assertThat(after(SILENT, THRESHOLD)).containsExactly(
                ProbeStreak.Transition.NONE, ProbeStreak.Transition.NONE, ProbeStreak.Transition.OPEN);
    }

    @Test
    void atStartup_WhenTheRoleDoesNotAnswer_OpensAtOnce() {
        assertThat(atStartup(SILENT)).isEqualTo(ProbeStreak.Transition.OPEN);
    }

    @Test
    void atStartup_WhenTheRoleAnswers_StaysClosed() {
        assertThat(atStartup(ANSWERED)).isEqualTo(ProbeStreak.Transition.NONE);
        assertThat(after(ANSWERED)).isEqualTo(ProbeStreak.Transition.NONE);
    }

    @Test
    void after_WhenOpenedAtStartupAndFailuresContinue_ReturnsNoFurtherTransition() {
        atStartup(SILENT);

        assertThat(after(SILENT, MANY)).containsOnly(ProbeStreak.Transition.NONE);
        assertThat(after(ANSWERED)).isEqualTo(ProbeStreak.Transition.CLOSE);
    }

    @ParameterizedTest
    @EnumSource(CircuitBreaker.State.class)
    void after_WhenAnsweredWithAnyBreakerState_ResetsTheStreak(CircuitBreaker.State breaker) {
        ProbeStreak failing = new ProbeStreak(THRESHOLD, THRESHOLD - 1);

        assertThat(failing.after(ANSWERED, breaker).next()).isEqualTo(new ProbeStreak(THRESHOLD));
    }

    @Test
    void after_WhenAnsweredWithTheBreakerClosed_ReturnsNoTransition() {
        assertThat(streak.after(ANSWERED, CircuitBreaker.State.CLOSED).transition()).isEqualTo(ProbeStreak.Transition.NONE);
    }

    @ParameterizedTest
    @EnumSource(value = CircuitBreaker.State.class, names = {"CLOSED"}, mode = EnumSource.Mode.EXCLUDE)
    void after_WhenAnsweredWithTheBreakerNotClosed_Closes(CircuitBreaker.State breaker) {
        assertThat(streak.after(ANSWERED, breaker).transition()).isEqualTo(ProbeStreak.Transition.CLOSE);
    }

    @ParameterizedTest
    @EnumSource(CircuitBreaker.State.class)
    void after_WhenSilentBelowTheThreshold_GrowsTheStreakWithoutATransition(CircuitBreaker.State breaker) {
        ProbeStreak.Step step = streak.after(SILENT, breaker);

        assertThat(step.next()).isEqualTo(new ProbeStreak(THRESHOLD, 1));
        assertThat(step.transition()).isEqualTo(ProbeStreak.Transition.NONE);
    }

    @ParameterizedTest
    @EnumSource(value = CircuitBreaker.State.class, names = {"OPEN"}, mode = EnumSource.Mode.EXCLUDE)
    void after_WhenSilentReachesTheThresholdWithTheBreakerNotOpen_Opens(CircuitBreaker.State breaker) {
        ProbeStreak failing = new ProbeStreak(THRESHOLD, THRESHOLD - 1);

        ProbeStreak.Step step = failing.after(SILENT, breaker);

        assertThat(step.next()).isEqualTo(new ProbeStreak(THRESHOLD, THRESHOLD));
        assertThat(step.transition()).isEqualTo(ProbeStreak.Transition.OPEN);
    }

    @Test
    void after_WhenSilentReachesTheThresholdWithTheBreakerOpen_ReturnsNoTransition() {
        ProbeStreak failing = new ProbeStreak(THRESHOLD, THRESHOLD - 1);

        assertThat(failing.after(SILENT, CircuitBreaker.State.OPEN).transition()).isEqualTo(ProbeStreak.Transition.NONE);
    }
}
