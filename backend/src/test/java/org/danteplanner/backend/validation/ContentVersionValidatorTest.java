package org.danteplanner.backend.validation;
import org.danteplanner.backend.planner.precondition.ContentVersionValidator;
import org.danteplanner.backend.support.LogCapture;
import org.danteplanner.backend.support.TestDataFactory;

import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.planner.gamedata.PlannerVersions;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.danteplanner.backend.support.Rejections.assertRejected;

/**
 * Unit tests for ContentVersionValidator.
 */
class ContentVersionValidatorTest {

    private static final PlannerVersions VERSIONS = TestDataFactory.gameDataRegistry().plannerVersions();

    private ContentVersionValidator validator;

    @BeforeEach
    void setUp() {
        validator = new ContentVersionValidator();
    }

    @Nested
    class ValidateVersionForCreateTests {

        @Test
        void creatableVersion_WhenMdCurrentVersion_Succeeds() {
            assertThatCode(() -> validator.creatableVersion(PlannerType.MIRROR_DUNGEON, 8, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                    .doesNotThrowAnyException();
        }

        @Test
        void creatableVersion_WhenMdOldVersion_Throws() {
            assertRejected(() -> validator.creatableVersion(PlannerType.MIRROR_DUNGEON, 5, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                    .withViolation("INVALID_CONTENT_VERSION")
                    .isInstanceOfSatisfying(PlannerValidationException.class,
                            ex -> assertThat(ex.getOriginalCode()).isEqualTo("INVALID_CONTENT_VERSION"));
        }

        @Test
        void creatableVersion_WhenMdFutureVersion_Throws() {
            assertRejected(() -> validator.creatableVersion(PlannerType.MIRROR_DUNGEON, 99, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                    .withViolation("INVALID_CONTENT_VERSION")
                    .isInstanceOfSatisfying(PlannerValidationException.class,
                            ex -> assertThat(ex.getOriginalCode()).isEqualTo("INVALID_CONTENT_VERSION"));
        }

        @Test
        void creatableVersion_WhenRrVersion1_Succeeds() {
            assertThatCode(() -> validator.creatableVersion(PlannerType.REFRACTED_RAILWAY, 1, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                    .doesNotThrowAnyException();
        }

        @Test
        void creatableVersion_WhenRrVersion5_Succeeds() {
            assertThatCode(() -> validator.creatableVersion(PlannerType.REFRACTED_RAILWAY, 5, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                    .doesNotThrowAnyException();
        }

        @Test
        void creatableVersion_WhenRrVersionNotInList_Throws() {
            assertRejected(() -> validator.creatableVersion(PlannerType.REFRACTED_RAILWAY, 3, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                    .withViolation("INVALID_CONTENT_VERSION")
                    .isInstanceOfSatisfying(PlannerValidationException.class,
                            ex -> assertThat(ex.getOriginalCode()).isEqualTo("INVALID_CONTENT_VERSION"));
        }

        @Test
        void creatableVersion_WhenAccepted_CarriesTheTypeAndTheVersion() {
            var version = validator.creatableVersion(PlannerType.REFRACTED_RAILWAY, 5, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused);

            assertThat(version.plannerType()).isEqualTo(PlannerType.REFRACTED_RAILWAY);
            assertThat(version.value()).isEqualTo(5);
        }

        @Test
        void creatableVersion_WhenRefused_LogsTheRefusal() {
            try (LogCapture capture = LogCapture.onThisThread(ContentVersionValidator.class)) {
                assertRejected(() -> validator.creatableVersion(PlannerType.MIRROR_DUNGEON, null, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                        .withViolation("CONTENT_VERSION_REQUIRED");
                assertRejected(() -> validator.creatableVersion(PlannerType.MIRROR_DUNGEON, 5, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                        .withViolation("INVALID_CONTENT_VERSION");
                assertThat(capture.at(Level.WARN)).extracting(ILoggingEvent::getFormattedMessage)
                        .containsExactly("Validation failed: content version is null",
                                "Validation failed: Mirror Dungeon create version 5 not in [8]");
            }
        }

        @Test
        void creatableVersion_WhenNullVersion_Throws() {
            assertRejected(() -> validator.creatableVersion(PlannerType.MIRROR_DUNGEON, null, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                    .withViolation("CONTENT_VERSION_REQUIRED")
                    .isInstanceOfSatisfying(PlannerValidationException.class,
                            ex -> assertThat(ex.getOriginalCode()).isEqualTo("CONTENT_VERSION_REQUIRED"));
        }
    }

    @Nested
    class PlannerVersionsFileTests {

        @Test
        void creatableVersion_WhenMdVersionIsAnEarlierListedSeason_ThrowsInvalidContentVersion() {
            assertRejected(() -> validator.creatableVersion(PlannerType.MIRROR_DUNGEON, 6, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                    .withViolation("INVALID_CONTENT_VERSION")
                    .isInstanceOfSatisfying(PlannerValidationException.class,
                            ex -> assertThat(ex.getOriginalCode()).isEqualTo("INVALID_CONTENT_VERSION"));
        }

        @Test
        void creatableVersion_WhenRrVersionIsNotListed_ThrowsInvalidContentVersion() {
            assertRejected(() -> validator.creatableVersion(PlannerType.REFRACTED_RAILWAY, 2, VERSIONS)
                    .orElseThrow(ContentVersionValidator::refused))
                    .withViolation("INVALID_CONTENT_VERSION")
                    .isInstanceOfSatisfying(PlannerValidationException.class,
                            ex -> assertThat(ex.getOriginalCode()).isEqualTo("INVALID_CONTENT_VERSION"));
        }
    }

}
