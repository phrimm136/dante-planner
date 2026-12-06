package org.danteplanner.backend.shared.exception;

import java.io.IOException;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.MethodParameter;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import org.apache.catalina.connector.ClientAbortException;

import org.danteplanner.backend.shared.sse.SseCapacityExceededException;

import static org.assertj.core.api.Assertions.assertThat;

class ApiExceptionHandlerDecisionsTest {

    @Nested
    class TypeMismatch {

        @Test
        void of_WhenAUuidPathVariableIsUnreadable_IsAnUnreadableUuid() throws Exception {
            assertThat(ApiExceptionHandler.TypeMismatchProblem.of(argumentMismatch("not-a-uuid", UUID.class)))
                    .isEqualTo(new ApiExceptionHandler.TypeMismatchProblem.UnreadableUuid());
        }

        @Test
        void of_WhenANonUuidTypeIsUnreadable_IsABadFormatNamingTheSimpleName() throws Exception {
            assertThat(ApiExceptionHandler.TypeMismatchProblem.of(argumentMismatch("abc", Integer.class)))
                    .isEqualTo(new ApiExceptionHandler.TypeMismatchProblem.BadFormat("Integer"));
        }

        @Test
        void of_WhenTheRequiredTypeIsUnknown_IsABadFormatNamingUnknown() throws Exception {
            assertThat(ApiExceptionHandler.TypeMismatchProblem.of(argumentMismatch("abc", null)))
                    .isEqualTo(new ApiExceptionHandler.TypeMismatchProblem.BadFormat("unknown"));
        }

        private MethodArgumentTypeMismatchException argumentMismatch(Object value, Class<?> requiredType)
                throws NoSuchMethodException {
            MethodParameter parameter = new MethodParameter(
                    TypeMismatch.class.getDeclaredMethod("target", UUID.class), 0);
            return new MethodArgumentTypeMismatchException(value, requiredType, "id", parameter, null);
        }

        @SuppressWarnings("unused")
        private void target(UUID id) {
        }
    }

    @Nested
    class Io {

        @Test
        void of_WhenTheClientAborted_IsAClientDisconnect() {
            assertThat(ApiExceptionHandler.IoFailure.of(new ClientAbortException()))
                    .isEqualTo(ApiExceptionHandler.IoFailure.CLIENT_DISCONNECT);
        }

        @ParameterizedTest
        @ValueSource(strings = {"Broken pipe", "Connection reset by peer", "Software caused connection abort",
                "Stream closed"})
        void of_WhenTheMessageCarriesADisconnectStrerror_IsAClientDisconnect(String message) {
            assertThat(ApiExceptionHandler.IoFailure.of(new IOException(message)))
                    .isEqualTo(ApiExceptionHandler.IoFailure.CLIENT_DISCONNECT);
        }

        @Test
        void of_WhenTheMessageIsNull_IsUnexpected() {
            assertThat(ApiExceptionHandler.IoFailure.of(new IOException()))
                    .isEqualTo(ApiExceptionHandler.IoFailure.UNEXPECTED);
        }

        @Test
        void of_WhenTheMessageNamesAnotherFailure_IsUnexpected() {
            assertThat(ApiExceptionHandler.IoFailure.of(new IOException("No space left on device")))
                    .isEqualTo(ApiExceptionHandler.IoFailure.UNEXPECTED);
        }
    }

    @Nested
    class Logging {

        @Test
        void of_WhenTheDomainExceptionIsReportable_IsReported() {
            Reportable reportable = new Reportable();

            assertThat(ApiExceptionHandler.HandledLogging.of(reportable))
                    .isEqualTo(new ApiExceptionHandler.HandledLogging.Reported(reportable));
        }

        @Test
        void of_WhenTheDomainExceptionIsNotReportable_IsWarnedWithItsMessage() {
            assertThat(ApiExceptionHandler.HandledLogging.of(new InvalidRequestException("CODE", "bad input")))
                    .isEqualTo(new ApiExceptionHandler.HandledLogging.Warned("bad input"));
        }

        @Test
        void of_WhenSseCapacityIsExceeded_IsWarnedWithItsMessage() {
            SseCapacityExceededException exceeded = SseCapacityExceededException.account(7L, 3);

            assertThat(ApiExceptionHandler.HandledLogging.of(exceeded))
                    .isEqualTo(new ApiExceptionHandler.HandledLogging.Warned(exceeded.getMessage()));
        }

        @Test
        void of_WhenTheExceptionIsAnythingElse_IsQuiet() {
            assertThat(ApiExceptionHandler.HandledLogging.of(new RuntimeException("boom")))
                    .isEqualTo(new ApiExceptionHandler.HandledLogging.Quiet());
        }
    }

    static class Reportable extends DomainException {

        Reportable() {
            super(ErrorKind.UNAVAILABLE, "CODE", "reported");
        }

        @Override
        public boolean reportable() {
            return true;
        }
    }
}
