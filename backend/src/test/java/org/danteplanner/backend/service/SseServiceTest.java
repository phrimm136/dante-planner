package org.danteplanner.backend.service;
import org.danteplanner.backend.shared.sse.SseCapacityExceededException;
import org.danteplanner.backend.shared.sse.SseService;
import org.danteplanner.backend.shared.sse.StreamSpread;
import org.danteplanner.backend.shared.sse.UniformStreamSpread;
import org.danteplanner.backend.shared.sse.StreamAccountProvider;
import org.danteplanner.backend.shared.sse.NotificationPreferenceProvider.Preferences;
import org.danteplanner.backend.support.FakeNotificationPreferences;
import org.danteplanner.backend.support.FakeStreamAccounts;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.SseStream;
import org.danteplanner.backend.support.UsersContract;
import org.danteplanner.backend.user.api.UserNotFoundException;

import org.danteplanner.backend.shared.sse.SseEnvelope;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.danteplanner.backend.shared.dto.NotificationSetting.ON;
import static org.danteplanner.backend.shared.dto.NotificationSetting.OFF;
import static org.danteplanner.backend.support.Rejections.assertRejected;

/**
 * Characterization tests pinning the observable emitter-lifecycle behavior of
 * {@link SseService}: connection registration, dead-emitter removal on send/heartbeat/
 * cleanup, and the JSON-serialization error path.
 *
 * <p>These tests exercise only the public API. A dead connection is simulated by
 * calling {@link SseEmitter#complete()} on the returned emitter; the next {@code send}
 * then throws {@link IllegalStateException}, which the service catches and treats as a
 * dead connection (identical to the production {@code IOException} path).</p>
 */
@ExtendWith(MockitoExtension.class)
class SseServiceTest {

    private static final Long USER_ID = 1L;
    private static final Long OTHER_USER_ID = 2L;
    private static final String CONNECTED_DATA = "{\"account\":\"ab12c\"}";

    /** Runs each submitted heartbeat on the calling thread, so a sweep's effects hold on return. */
    private static final TaskExecutor SAME_THREAD = Runnable::run;

    private static final StreamSpread SPREAD = new UniformStreamSpread();

    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    private static final int ACCOUNT_CAP = 10;

    private static final int CONCURRENT_SUBSCRIBES = 20;

    private final FakeUsers users = new FakeUsers();

    private final FakeNotificationPreferences preferenceProvider = new FakeNotificationPreferences(users);

    private final StreamAccountProvider accountProvider = new FakeStreamAccounts(users);

    @Mock
    private ObjectMapper mockedMapper;

    private ObjectMapper objectMapper;
    private SseService sseService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        sseService = new SseService(objectMapper, preferenceProvider, accountProvider, SAME_THREAD, SPREAD, CLOCK);
        users.add(UsersContract.newUser().id(USER_ID).build());
        users.add(UsersContract.newUser().id(OTHER_USER_ID).build());
        preferenceProvider.set(USER_ID, allEnabledSettings());
        preferenceProvider.set(OTHER_USER_ID, allEnabledSettings());
    }

    private Preferences allEnabledSettings() {
        return new Preferences(ON, ON, ON);
    }

    @Nested
    class Subscribe {

        @Test
        void subscribe_WhenNewDevice_RegistersConnection() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID());

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(1);
        }

        @Test
        void subscribe_WhenSameDeviceHoldsNineStreams_RegistersATenth() throws IOException {
            Long userId = 7L;
            users.add(UsersContract.newUser().id(userId).build());
            UUID deviceId = UUID.randomUUID();
            for (int i = 0; i < ACCOUNT_CAP - 1; i++) {
                sseService.subscribe(userId, deviceId);
            }

            sseService.subscribe(userId, deviceId);

            assertThat(sseService.getActiveConnectionCount(userId)).isEqualTo(ACCOUNT_CAP);
        }

        @Test
        void subscribe_WhenTheUserHasASuffix_NamesItsAccountInTheFirstFrame() throws Exception {
            Long userId = 9L;
            users.add(UsersContract.newUser().id(userId).usernameSuffix("ab12c").build());

            SseEmitter emitter = sseService.subscribe(userId, UUID.randomUUID());

            assertThat(SseStream.framesOf(emitter)).first()
                    .isEqualTo(new SseStream.Frame("connected", "{\"account\":\"ab12c\"}"));
        }

        @Test
        void subscribe_WhenTheStreamOpens_DeclaresAZeroRetryInTheConnectedFrame() throws Exception {
            Long userId = 9L;
            users.add(UsersContract.newUser().id(userId).usernameSuffix("ab12c").build());

            SseEmitter emitter = sseService.subscribe(userId, UUID.randomUUID());

            assertThat(SseStream.wireOf(emitter))
                    .startsWith("retry:0\nevent:connected\ndata:{\"account\":\"ab12c\"}\n\n");
        }

        @Test
        void subscribe_WhenTheUserDoesNotExist_ThrowsAndRegistersNothing() {
            Long absent = 404L;

            assertRejected(() -> sseService.subscribe(absent, UUID.randomUUID()))
                    .withCode("USER_NOT_FOUND")
                    .isInstanceOf(UserNotFoundException.class);
            assertThat(sseService.getActiveConnectionCount(absent)).isZero();
        }

        @Test
        void subscribe_WhenTheSettingsReadFails_PropagatesAndRegistersNothing() {
            DataAccessResourceFailureException failure = new DataAccessResourceFailureException("settings unavailable");
            SseService service = new SseService(objectMapper, userId -> {
                throw failure;
            }, accountProvider, SAME_THREAD, SPREAD, CLOCK);

            assertThatThrownBy(() -> service.subscribe(USER_ID, UUID.randomUUID())).isSameAs(failure);
            assertThat(service.getActiveConnectionCount(USER_ID)).isZero();
        }

        @Test
        void subscribe_WhenMultipleDevices_CountsAll() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID());
            sseService.subscribe(USER_ID, UUID.randomUUID());

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(2);
        }
    }

    @Nested
    class AccountCap {

        @Test
        void subscribe_WhenTheAccountHoldsTenStreams_RefusesTheEleventhAndKeepsTen() throws IOException {
            for (int i = 0; i < ACCOUNT_CAP; i++) {
                sseService.subscribe(USER_ID, UUID.randomUUID());
            }

            assertThatThrownBy(() -> sseService.subscribe(USER_ID, UUID.randomUUID()))
                    .isInstanceOf(SseCapacityExceededException.class)
                    .hasMessage("SSE connection limit reached for account of user " + USER_ID + " (max 10)");
            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(ACCOUNT_CAP);
        }

        @Test
        void subscribe_WhenOneOfTenStreamsHasEnded_AcceptsANewOne() throws IOException {
            SseEmitter first = sseService.subscribe(USER_ID, UUID.randomUUID());
            for (int i = 1; i < ACCOUNT_CAP; i++) {
                sseService.subscribe(USER_ID, UUID.randomUUID());
            }
            first.complete();
            sseService.sweepSseHeartbeats();

            sseService.subscribe(USER_ID, UUID.randomUUID());

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(ACCOUNT_CAP);
        }

        @Test
        void subscribe_WhenAnotherAccountHoldsTenStreams_AcceptsThisAccount() throws IOException {
            for (int i = 0; i < ACCOUNT_CAP; i++) {
                sseService.subscribe(USER_ID, UUID.randomUUID());
            }

            sseService.subscribe(OTHER_USER_ID, UUID.randomUUID());

            assertThat(sseService.getActiveConnectionCount(OTHER_USER_ID)).isEqualTo(1);
        }

        @Test
        void subscribe_WhenTwentyArriveAtOnce_RegistersExactlyTenAndRefusesTen() {
            CyclicBarrier start = new CyclicBarrier(CONCURRENT_SUBSCRIBES);
            List<String> registered = new CopyOnWriteArrayList<>();
            List<String> refused = new CopyOnWriteArrayList<>();
            List<String> unexpected = new CopyOnWriteArrayList<>();
            List<Thread> subscribers = IntStream.range(0, CONCURRENT_SUBSCRIBES)
                    .mapToObj(i -> new Thread(() -> {
                        try {
                            start.await();
                            sseService.subscribe(USER_ID, UUID.randomUUID());
                            registered.add("subscriber " + i);
                        } catch (SseCapacityExceededException e) {
                            refused.add("subscriber " + i);
                        } catch (IOException | BrokenBarrierException | RuntimeException e) {
                            unexpected.add("subscriber " + i + ": " + e);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }))
                    .toList();

            subscribers.forEach(Thread::start);
            subscribers.forEach(thread -> Hang.ended(thread, "a concurrent subscribe"));

            assertThat(unexpected).isEmpty();
            assertThat(registered).hasSize(ACCOUNT_CAP);
            assertThat(refused).hasSize(CONCURRENT_SUBSCRIBES - ACCOUNT_CAP);
            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(ACCOUNT_CAP);
        }
    }

    @Nested
    class SendToUser {

        @Test
        void sendToUser_WhenEmitterDead_RemovesConnection() throws IOException {
            UUID deviceId = UUID.randomUUID();
            SseEmitter emitter = sseService.subscribe(USER_ID, deviceId);
            emitter.complete();
            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(1);

            sseService.sendToUser(USER_ID, "notify:comment", Map.of("k", "v"));

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isZero();
        }

        @Test
        void sendToUser_WhenTheUserHasTwoDevices_SendsToBoth() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID()).complete();
            sseService.subscribe(USER_ID, UUID.randomUUID()).complete();

            sseService.sendToUser(USER_ID, "notify:comment", Map.of("k", "v"));

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isZero();
        }

        @Test
        void sendToUser_WhenCommentNotificationsOff_DoesNotSend() throws IOException {
            preferenceProvider.set(USER_ID, new Preferences(OFF, ON, ON));
            SseEmitter emitter = sseService.subscribe(USER_ID, UUID.randomUUID());
            emitter.complete();

            sseService.sendToUser(USER_ID, "notify:comment", Map.of("k", "v"));

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(1);
        }

        @Test
        void sendToUser_WhenSerializationFails_DoesNotThrowNorRemove() throws Exception {
            when(mockedMapper.writeValueAsString(any()))
                    .thenReturn(CONNECTED_DATA)
                    .thenThrow(new JacksonException("boom") {});
            SseService service = new SseService(mockedMapper, preferenceProvider, accountProvider, SAME_THREAD, SPREAD, CLOCK);
            service.subscribe(USER_ID, UUID.randomUUID());

            assertThatCode(() -> service.sendToUser(USER_ID, "notify:comment", Map.of("k", "v")))
                    .doesNotThrowAnyException();
            assertThat(service.getActiveConnectionCount(USER_ID)).isEqualTo(1);
        }

        @Test
        void sendToUser_WhenEventTypeUnrecognized_DoesNotDeliver() throws Exception {
            when(mockedMapper.writeValueAsString(any())).thenReturn(CONNECTED_DATA);
            SseService service = new SseService(mockedMapper, preferenceProvider, accountProvider, SAME_THREAD, SPREAD, CLOCK);
            service.subscribe(USER_ID, UUID.randomUUID());

            service.sendToUser(USER_ID, "notify:something-this-node-cannot-name", Map.of("k", "v"));

            // Serialization is the first step of delivery, so never reaching it is what proves the
            // event was dropped rather than sent.
            verify(mockedMapper, never()).writeValueAsString(isA(Map.class));
            assertThat(service.getActiveConnectionCount(USER_ID)).isEqualTo(1);
        }
    }

    @Nested
    class BroadcastToAll {

        @Test
        void broadcastToAll_WhenEmitterDead_RemovesConnection() throws IOException {
            UUID deviceId = UUID.randomUUID();
            SseEmitter emitter = sseService.subscribe(USER_ID, deviceId);
            emitter.complete();
            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(1);

            sseService.broadcastToAll(new SseEnvelope.UserExclusion.None(), "notify:published", Map.of("k", "v"));

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isZero();
        }

        @Test
        void broadcastToAll_WhenAUserIsExcluded_SkipsOnlyThatUsersEmitters() throws IOException {
            Long excludedUser = USER_ID;
            Long otherUser = OTHER_USER_ID;
            sseService.subscribe(excludedUser, UUID.randomUUID()).complete();
            sseService.subscribe(otherUser, UUID.randomUUID()).complete();

            sseService.broadcastToAll(new SseEnvelope.UserExclusion.User(excludedUser), "notify:published",
                    Map.of("k", "v"));

            assertThat(sseService.getActiveConnectionCount(excludedUser)).isEqualTo(1);
            assertThat(sseService.getActiveConnectionCount(otherUser)).isZero();
        }

        @Test
        void broadcastToAll_WhenSerializationFails_DoesNotThrow() throws Exception {
            when(mockedMapper.writeValueAsString(any()))
                    .thenReturn(CONNECTED_DATA)
                    .thenThrow(new JacksonException("boom") {});
            SseService service = new SseService(mockedMapper, preferenceProvider, accountProvider, SAME_THREAD, SPREAD, CLOCK);
            service.subscribe(USER_ID, UUID.randomUUID());

            assertThatCode(() -> service.broadcastToAll(null, "notify:published", Map.of("k", "v")))
                    .doesNotThrowAnyException();
            assertThat(service.getActiveConnectionCount(USER_ID)).isEqualTo(1);
        }
    }

    @Nested
    class SweepSseHeartbeats {

        @Test
        void sweepSseHeartbeats_WhenEmitterDead_RemovesConnection() throws IOException {
            SseEmitter emitter = sseService.subscribe(USER_ID, UUID.randomUUID());
            emitter.complete();
            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(1);

            sseService.sweepSseHeartbeats();

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isZero();
        }

        @Test
        void sweepSseHeartbeats_WhenEmitterLive_KeepsConnection() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID());

            sseService.sweepSseHeartbeats();

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(1);
        }
    }

    @Nested
    class CleanupZombieConnections {

        @Test
        void cleanupZombieConnections_WhenEmitterDead_RemovesConnection() throws IOException {
            SseEmitter emitter = sseService.subscribe(USER_ID, UUID.randomUUID());
            emitter.complete();
            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(1);

            sseService.cleanupZombieConnections();

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isZero();
        }

        @Test
        void cleanupZombieConnections_WhenEmitterLive_KeepsConnection() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID());

            sseService.cleanupZombieConnections();

            assertThat(sseService.getActiveConnectionCount(USER_ID)).isEqualTo(1);
        }
    }
}
