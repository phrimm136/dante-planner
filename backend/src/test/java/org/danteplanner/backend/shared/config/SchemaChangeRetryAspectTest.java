package org.danteplanner.backend.shared.config;

import java.sql.SQLException;
import java.sql.SQLSyntaxErrorException;

import org.springframework.orm.jpa.JpaSystemException;

import org.hibernate.exception.GenericJDBCException;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.comment.exception.CommentNotFoundException;
import org.danteplanner.backend.shared.config.SchemaChangeRetryAspect.Attempts;
import org.danteplanner.backend.shared.config.SchemaChangeRetryAspect.ReadFailure;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaChangeRetryAspectTest {

    private static final String TABLE_DEFINITION_CHANGED_MESSAGE =
            "Table definition has changed, please retry transaction";
    private static final String GENERAL_ERROR_STATE = "HY000";
    private static final int ER_TABLE_DEF_CHANGED = 1412;
    private static final int ER_NO_SUCH_TABLE = 1146;

    @Test
    void readFailure_WhenSpringDataJpaSurfacesTheDriverError_IsTableDefinitionChanged() {
        SQLException driver = new SQLException(TABLE_DEFINITION_CHANGED_MESSAGE, GENERAL_ERROR_STATE,
                ER_TABLE_DEF_CHANGED);
        JpaSystemException surfaced = new JpaSystemException(new GenericJDBCException(
                "JDBC exception executing SQL [" + TABLE_DEFINITION_CHANGED_MESSAGE + "]", driver));

        assertThat(ReadFailure.of(surfaced)).isEqualTo(ReadFailure.TABLE_DEFINITION_CHANGED);
    }

    @Test
    void readFailure_WhenAnotherSqlErrorSurfaces_IsOther() {
        SQLSyntaxErrorException driver = new SQLSyntaxErrorException("Table 'ddl_retry.missing' doesn't exist",
                "42S02", ER_NO_SUCH_TABLE);

        assertThat(ReadFailure.of(new JpaSystemException(new GenericJDBCException("missing", driver))))
                .isEqualTo(ReadFailure.OTHER);
    }

    @Test
    void readFailure_WhenADomainExceptionSurfaces_IsOther() {
        assertThat(ReadFailure.of(new CommentNotFoundException(0L))).isEqualTo(ReadFailure.OTHER);
    }

    @Test
    void readFailure_WhenTheCauseChainLoops_IsOther() {
        IllegalStateException first = new IllegalStateException("first");
        IllegalStateException second = new IllegalStateException("second", first);
        first.initCause(second);

        assertThat(ReadFailure.of(first)).isEqualTo(ReadFailure.OTHER);
    }

    @Test
    void attempts_WhenAReadOnlyTransactionStartsHere_RetriesOnce() {
        assertThat(Attempts.of(true, false)).isEqualTo(Attempts.RETRY_ONCE);
    }

    @Test
    void attempts_WhenAReadOnlyMethodJoinsAnActiveTransaction_RunsOnce() {
        assertThat(Attempts.of(true, true)).isEqualTo(Attempts.SINGLE);
    }

    @Test
    void attempts_WhenTheTransactionWrites_RunsOnce() {
        assertThat(Attempts.of(false, false)).isEqualTo(Attempts.SINGLE);
    }
}
