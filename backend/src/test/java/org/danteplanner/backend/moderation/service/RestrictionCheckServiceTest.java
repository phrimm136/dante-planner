package org.danteplanner.backend.moderation.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.method.HandlerMethod;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.danteplanner.backend.shared.restriction.Clearance;
import org.danteplanner.backend.shared.restriction.RestrictionDuty;
import org.danteplanner.backend.shared.restriction.RestrictionDutyInterceptor;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.fixture.restriction.DeclaredHandlersFixture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.Rejections.assertRejected;

@ExtendWith(ProofScope.class)
class RestrictionCheckServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-15T12:00:00Z");

    private final FakeUsers users = new FakeUsers();
    private final RestrictionCheckService check = new RestrictionCheckService(Clock.fixed(NOW, ZoneOffset.UTC));
    private final User user = users.add(TestDataFactory.unsavedUser(1L));

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.clearContext();
    }

    @Test
    void clear_WhenTheUserIsUnrestricted_AnswersTheMember() {
        assertThat(check.clear(held()).userId()).isEqualTo(user.getId());
    }

    @Test
    void clear_WhenTheUserIsUnrestricted_RecordsTheClearanceForThatMember() {
        bindRestrictedRequest(user.getId());

        check.clear(held());

        assertThat(storedDuty()).isEqualTo(new RestrictionDuty.Cleared(new Clearance.Member(user.getId())));
    }

    @Test
    void clear_WhenTheUserIsBanned_RefusesWithTheBanCodeAndRecordsNothing() {
        TestDataFactory.ban(user, NOW.minus(Duration.ofDays(1)), null);
        bindRestrictedRequest(user.getId());

        assertRejected(() -> check.clear(held())).withCode("USER_BANNED");

        assertThat(storedDuty()).isInstanceOf(RestrictionDuty.CheckDue.class);
    }

    @Test
    void clear_WhenTheUserIsTimedOut_RefusesWithTheTimeoutCode() {
        TestDataFactory.timeOut(user, NOW.plus(Duration.ofMinutes(1)));

        assertRejected(() -> check.clear(held())).withCode("USER_TIMED_OUT");
    }

    @Test
    void clear_WhenTheTimeoutHasEnded_AnswersTheMember() {
        TestDataFactory.timeOut(user, NOW);

        assertThat(check.clear(held()).userId()).isEqualTo(user.getId());
    }

    @Test
    void clear_WhenTheUserIsBothBannedAndTimedOut_RefusesWithTheBanCode() {
        TestDataFactory.ban(user, NOW.minus(Duration.ofDays(1)), null);
        TestDataFactory.timeOut(user, NOW.plus(Duration.ofMinutes(1)));

        assertRejected(() -> check.clear(held())).withCode("USER_BANNED");
    }

    private HeldAccount held() {
        return Proofs.heldAccount(users.findById(user.getId()));
    }

    private static Object storedDuty() {
        return RequestContextHolder.currentRequestAttributes()
                .getAttribute(RestrictionDuty.DUTY_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
    }

    private static void bindRestrictedRequest(Long principal) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            new RestrictionDutyInterceptor().preHandle(request, new MockHttpServletResponse(),
                    new HandlerMethod(new DeclaredHandlersFixture(), DeclaredHandlersFixture.class.getMethod("restricted")));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }
}
