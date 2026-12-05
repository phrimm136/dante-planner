package org.danteplanner.backend.support;

import java.time.Clock;
import java.util.List;

import org.springframework.data.redis.RedisConnectionFailureException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.danteplanner.backend.support.RecordingSessionEndHandler.EndAllSessions;
import org.danteplanner.backend.support.RecordingSessionEndHandler.Failed;
import org.danteplanner.backend.support.RecordingSessionEndHandler.Operation;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.service.UserAccountLifecycleService;
import org.danteplanner.backend.user.validation.RoleChangeValidator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, ProofScope.class})
@ExtendWith(ScriptedFailuresCheck.class)
class RecordingSessionEndHandlerTest {

    private static final long USER_ID = 7L;
    private static final int GRACE_PERIOD_DAYS = 30;

    @Mock
    private UserRepository userRepository;

    private final FakeUsers accounts = new FakeUsers();

    private final FakeAccountLocks accountLocks = new FakeAccountLocks(accounts);

    private final RecordingSessionEndHandler sessions = new RecordingSessionEndHandler();

    @Test
    void calls_WhenTheRealLifecycleDeletesAnAccount_RecordThatAllItsSessionsEnd() {
        accounts.add(TestDataFactory.unsavedUser(USER_ID));
        when(userRepository.softDelete(AccountMatchers.owned(USER_ID), any(), any())).thenReturn(1);

        new UserAccountLifecycleService(userRepository, accountLocks, List.of(), sessions,
                new RoleChangeValidator(userRepository), Clock.systemUTC(), GRACE_PERIOD_DAYS).deleteAccount(USER_ID);

        assertThat(sessions.calls()).containsExactly(new EndAllSessions(USER_ID));
    }

    @Test
    void failNext_WhenScripted_FailsOneCallAndThenRecovers() {
        accounts.add(TestDataFactory.unsavedUser(USER_ID));
        when(userRepository.softDelete(AccountMatchers.owned(USER_ID), any(), any())).thenReturn(1);
        RedisConnectionFailureException down = new RedisConnectionFailureException("down");
        sessions.failNext(Operation.END_ALL_SESSIONS, down);
        UserAccountLifecycleService lifecycle =
                new UserAccountLifecycleService(userRepository, accountLocks, List.of(), sessions,
                new RoleChangeValidator(userRepository), Clock.systemUTC(), GRACE_PERIOD_DAYS);

        assertThatThrownBy(() -> lifecycle.deleteAccount(USER_ID))
                .isInstanceOf(RedisConnectionFailureException.class)
                .hasMessage("down");
        sessions.endAllSessions(USER_ID);

        assertThat(sessions.calls())
                .containsExactly(new Failed(Operation.END_ALL_SESSIONS, down), new EndAllSessions(USER_ID));
    }
}
