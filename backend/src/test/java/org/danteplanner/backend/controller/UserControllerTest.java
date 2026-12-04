package org.danteplanner.backend.controller;
import org.danteplanner.backend.support.AccountMatchers;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.FakeAccountLocks;
import org.danteplanner.backend.user.controller.UserController;

import jakarta.servlet.http.Cookie;
import org.danteplanner.backend.shared.outbox.entity.DomainEvent;
import org.danteplanner.backend.shared.outbox.entity.DomainEventType;
import org.danteplanner.backend.shared.outbox.repository.DomainEventRepository;
import org.danteplanner.backend.shared.outbox.service.DomainEventRecorder;
import org.danteplanner.backend.shared.security.Viewer;
import org.danteplanner.backend.support.RecordingSessionEndHandler;
import org.danteplanner.backend.support.RecordingSessionEndHandler.EndAllSessions;
import org.danteplanner.backend.support.RecordingSessionEndHandler.EndSession;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.dto.UpdateUserSettingsRequest;
import org.danteplanner.backend.user.dto.UserDeletionResponse;
import org.danteplanner.backend.user.dto.UserSettingsResponse;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.entity.UserSettings;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.repository.UserSettingsRepository;
import org.danteplanner.backend.user.service.UserAccountLifecycleService;
import org.danteplanner.backend.user.validation.RoleChangeValidator;
import org.danteplanner.backend.user.service.UserSettingsService;
import org.danteplanner.backend.shared.util.CookieConstants;
import org.danteplanner.backend.shared.util.CookieUtils;
import org.danteplanner.backend.user.api.SessionEndHandler.SessionToken;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith({MockitoExtension.class, ProofScope.class})
class UserControllerTest {

    @Mock
    private UserRepository userRepository;

    private final FakeUsers accounts = new FakeUsers();

    private final FakeAccountLocks accountLocks = new FakeAccountLocks(accounts);

    @Mock
    private UserSettingsRepository userSettingsRepository;

    @Mock
    private DomainEventRepository domainEventRepository;

    private final RecordingSessionEndHandler sessionEndHandler = new RecordingSessionEndHandler();

    /**
     * Real, so the auth cookies the controller clears are inspectable state on the response.
     */
    private final CookieUtils cookieUtils = new CookieUtils(true, "", "Lax");

    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    private UserController userController;

    private static final Instant NOW = Instant.parse("2026-11-23T10:15:30Z");
    private static final int GRACE_PERIOD_DAYS = 30;
    private static final Long TEST_USER_ID = 123L;
    private static final String TEST_ACCESS_TOKEN = "test-access-token";
    private static final String TEST_REFRESH_TOKEN = "test-refresh-token";
    private static final UUID DEVICE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000d1");

    @BeforeEach
    void setUp() {
        userController = controllerWithGracePeriod(GRACE_PERIOD_DAYS);
    }

    private UserController controllerWithGracePeriod(int gracePeriodDays) {
        return new UserController(
                new UserAccountLifecycleService(userRepository, accountLocks, List.of(), sessionEndHandler,
                        new RoleChangeValidator(userRepository), Clock.systemUTC(), gracePeriodDays),
                null,
                new UserSettingsService(userSettingsRepository, userRepository,
                        new DomainEventRecorder(domainEventRepository, new ObjectMapper(), event -> { })),
                null, sessionEndHandler, cookieUtils, Clock.fixed(NOW, ZoneOffset.UTC), gracePeriodDays);
    }

    private User givenAnAccount(Long userId) {
        User user = TestDataFactory.unsavedUser(userId);
        accounts.add(user);
        lenient().when(userRepository.softDelete(AccountMatchers.owned(userId), any(), any())).thenReturn(1);
        return user;
    }

    @Nested
    class DeleteMyAccountTests {

        @BeforeEach
        void putAuthCookiesOnRequest() {
            request.setCookies(
                    new Cookie(CookieConstants.ACCESS_TOKEN, TEST_ACCESS_TOKEN),
                    new Cookie(CookieConstants.REFRESH_TOKEN, TEST_REFRESH_TOKEN));
        }

        @Test
        void deleteMyAccount_WhenAuthenticated_ReturnsSuccessResponse() {
            // Arrange
            givenAnAccount(TEST_USER_ID);

            // Act
            ResponseEntity<UserDeletionResponse> result = userController.deleteMyAccount(new Viewer.Member(TEST_USER_ID), request, response, DEVICE_ID);

            // Assert
            assertThat(result).isNotNull();
            assertThat(result.getStatusCode().value()).isEqualTo(200);

            UserDeletionResponse body = result.getBody();
            assertThat(body).isNotNull();
            assertThat(body.message()).isEqualTo("Account scheduled for deletion");
            assertThat(body.deletedAt()).isEqualTo(NOW);
            verify(userRepository).softDelete(AccountMatchers.owned(TEST_USER_ID), any(), eq(body.permanentDeleteAt()));
            assertThat(body.gracePeriodDays()).isEqualTo(GRACE_PERIOD_DAYS);
        }

        @Test
        void deleteMyAccount_WhenAuthenticated_BlacklistsTokensAndClearsCookies() {
            // Arrange
            givenAnAccount(TEST_USER_ID);

            // Act
            userController.deleteMyAccount(new Viewer.Member(TEST_USER_ID), request, response, DEVICE_ID);

            // Assert - both auth cookies come back expired, so the browser drops them
            Cookie clearedAccess = response.getCookie(CookieConstants.ACCESS_TOKEN);
            assertThat(clearedAccess).isNotNull();
            assertThat(clearedAccess.getMaxAge()).isEqualTo(0);
            Cookie clearedRefresh = response.getCookie(CookieConstants.REFRESH_TOKEN);
            assertThat(clearedRefresh).isNotNull();
            assertThat(clearedRefresh.getMaxAge()).isEqualTo(0);
            // Blacklisting lands in Redis and has no response-visible form; asserting it as state
            // needs the containerized tier with a live TokenBlacklistService. The arguments prove
            // both tokens were read from their own cookies.
            assertThat(sessionEndHandler.calls()).containsExactly(
                    new EndAllSessions(TEST_USER_ID),
                    new EndSession(List.of(
                            new SessionToken.Access(TEST_ACCESS_TOKEN), new SessionToken.Refresh(TEST_REFRESH_TOKEN)),
                            DEVICE_ID));
        }

        @Test
        void deleteMyAccount_WhenIdempotent_ReturnsExistingScheduledDate() {
            // Arrange - simulate second call returning same scheduled date
            Instant originalScheduledAt = Instant.now().plus(Duration.ofDays(25));
            TestDataFactory.softDelete(givenAnAccount(TEST_USER_ID), Instant.now(), originalScheduledAt);

            // Act
            ResponseEntity<UserDeletionResponse> result = userController.deleteMyAccount(new Viewer.Member(TEST_USER_ID), request, response, DEVICE_ID);

            // Assert
            assertThat(result).isNotNull();
            assertThat(result.getStatusCode().value()).isEqualTo(200);
            assertThat(result.getBody().permanentDeleteAt()).isEqualTo(originalScheduledAt);
        }

        @Test
        void deleteMyAccount_WhenAuthenticated_PassesUserIdToLifecycleService() {
            // Arrange
            Long userId = 456L;
            givenAnAccount(userId);

            // Act
            ResponseEntity<UserDeletionResponse> result =
                    userController.deleteMyAccount(new Viewer.Member(userId), request, response, DEVICE_ID);

            // Assert
            verify(userRepository).softDelete(AccountMatchers.owned(userId), any(), eq(result.getBody().permanentDeleteAt()));
        }

        @Test
        void deleteMyAccount_WhenConfiguredGracePeriod_UsesItInResponse() {
            // Arrange
            int customGracePeriod = 60;
            userController = controllerWithGracePeriod(customGracePeriod);
            givenAnAccount(TEST_USER_ID);

            // Act
            ResponseEntity<UserDeletionResponse> result = userController.deleteMyAccount(new Viewer.Member(TEST_USER_ID), request, response, DEVICE_ID);

            // Assert
            assertThat(result.getBody().gracePeriodDays()).isEqualTo(customGracePeriod);
        }
    }

    @Nested
    class UpdateSettingsTests {

        @Test
        void updateSettings_WhenSettingsUpdated_RecordsTheEventAndPublishesNothingInline() {
            // Arrange
            UpdateUserSettingsRequest updateRequest = new UpdateUserSettingsRequest(true, null, null, null);
            User user = TestDataFactory.unsavedUser(TEST_USER_ID);
            ReflectionTestUtils.setField(user, "publicId", UUID.randomUUID());
            when(userSettingsRepository.findByUserId(TEST_USER_ID)).thenReturn(Optional.empty(),
                    Optional.of(UserSettings.builder().userId(TEST_USER_ID).build()));
            when(userSettingsRepository.insertDefaults(TEST_USER_ID)).thenReturn(1);
            when(userSettingsRepository.update(TEST_USER_ID, updateRequest.change())).thenReturn(1);
            when(userRepository.findByIdAndDeletedAtIsNull(TEST_USER_ID)).thenReturn(Optional.of(user));
            when(domainEventRepository.insert(any(DomainEvent.class))).thenAnswer(invocation -> {
                DomainEvent event = invocation.getArgument(0);
                ReflectionTestUtils.setField(event, "id", 1L);
                return event;
            });

            // Act
            ResponseEntity<UserSettingsResponse> result =
                    userController.updateSettings(new Viewer.Member(TEST_USER_ID), updateRequest);

            // Assert
            assertThat(result.getStatusCode().value()).isEqualTo(200);
            assertThat(result.getBody()).isEqualTo(new UserSettingsResponse(true, true, true, true, false));
            ArgumentCaptor<DomainEvent> recorded = ArgumentCaptor.forClass(DomainEvent.class);
            verify(domainEventRepository).insert(recorded.capture());
            assertThat(recorded.getValue().getEventType()).isEqualTo(DomainEventType.SETTINGS_CHANGED);
            assertThat(recorded.getValue().getPayload()).isEqualTo("{\"userId\":123}");
        }
    }
}
