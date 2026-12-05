package org.danteplanner.backend.support;

import java.lang.reflect.Method;
import java.util.Arrays;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import org.danteplanner.backend.shared.lock.LockOrder.LockRequest;
import org.danteplanner.backend.shared.lock.LockOrder.Mode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LockClauseCheckTest {

    private static final String LOCKING = "select u1_0.id from users u1_0 where u1_0.id=? for update";

    @Test
    void inspect_WhenATestIssuesItsOwnLockingStatement_Passes() {
        assertThatCode(() -> LockClauseCheck.inspect(LOCKING)).doesNotThrowAnyException();
    }

    @Test
    void inspect_WhenProductionCodeIssuesALockingStatementOutsideTheLockOrder_FailsNamingTheStatement() {
        assertThatThrownBy(() -> LockClauseCheck.inspectFromProduction(LOCKING))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("outside LockOrder.acquire")
                .hasMessageContaining(LOCKING);
    }

    @Test
    void inspect_WhenASharedLockOrTheOldSharedFormRunsOutsideTheLockOrder_Fails() {
        assertThatThrownBy(() -> LockClauseCheck.inspectFromProduction("select 1 from users for share"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("outside LockOrder.acquire");
        assertThatThrownBy(() -> LockClauseCheck.inspectFromProduction("SELECT 1 FROM users LOCK IN SHARE MODE"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("outside LockOrder.acquire");
    }

    @Test
    void inspect_WhenALockingStatementRunsInsideTheLockOrder_Passes() {
        assertThatCode(() -> ProofScope.around(() -> Proofs.underLock(new LockRequest.Account(5L, Mode.SHARED),
                witness -> {
                    LockClauseCheck.inspectFromProduction(LOCKING);
                    return witness;
                }))).doesNotThrowAnyException();
    }

    @Test
    void inspect_WhenTheStatementTakesNoLock_Passes() {
        assertThatCode(() -> LockClauseCheck.inspect("select c.update_count from planner_stats c where c.id=?"))
                .doesNotThrowAnyException();
    }

    @Test
    void frozen_WhenEachEntryIsResolved_IsStillALockingRepositoryMethod() {
        assertThat(LockClauseCheck.FROZEN).allSatisfy(site -> {
            String type = site.substring(0, site.lastIndexOf('.'));
            String name = site.substring(site.lastIndexOf('.') + 1);
            assertThat(Arrays.stream(Class.forName(type).getMethods()).filter(method -> method.getName().equals(name)))
                    .as("%s is frozen but no longer exists; delete its line", site)
                    .singleElement()
                    .matches(LockClauseCheckTest::locks, "takes a lock");
        });
    }

    private static boolean locks(Method method) {
        Query query = method.getAnnotation(Query.class);
        return method.isAnnotationPresent(Lock.class)
                || (query != null && LockClauseCheck.LOCK_CLAUSE.matcher(query.value()).find());
    }
}
