package org.danteplanner.backend.service;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.danteplanner.backend.shared.sse.AbstractSseService;
import org.danteplanner.backend.shared.sse.SseCapacityExceededException;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.sse.SseService;
import org.danteplanner.backend.shared.sse.StreamSessionProvider;
import org.danteplanner.backend.shared.sse.StreamSpread;
import org.danteplanner.backend.shared.sse.UniformStreamSpread;
import org.danteplanner.backend.shared.sse.StreamAccountProvider;
import org.danteplanner.backend.shared.sse.NotificationPreferenceProvider.Preferences;
import org.danteplanner.backend.support.FakeNotificationPreferences;
import org.danteplanner.backend.support.FakeStreamAccounts;
import org.danteplanner.backend.support.FakeStreamSessions;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LogCapture;
import org.danteplanner.backend.support.SseStream;
import org.danteplanner.backend.support.UsersContract;
import org.danteplanner.backend.user.api.UserNotFoundException;

import org.danteplanner.backend.shared.sse.SseEnvelope;
import io.micrometer.core.instrument.search.RequiredSearch;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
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

    private final FakeStreamSessions sessions = new FakeStreamSessions();

    private static final StreamSessionProvider.PresentedTokens NO_TOKEN =
            new StreamSessionProvider.PresentedTokens.NoToken();

    @Mock
    private ObjectMapper mockedMapper;

    private ObjectMapper objectMapper;
    private SseService sseService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        sseService = new SseService(objectMapper, preferenceProvider, accountProvider, sessions, SAME_THREAD, SPREAD, CLOCK);
        users.add(UsersContract.newUser().id(USER_ID).build());
        users.add(UsersContract.newUser().id(OTHER_USER_ID).build());
        preferenceProvider.set(USER_ID, allEnabledSettings());
        preferenceProvider.set(OTHER_USER_ID, allEnabledSettings());
    }

    private static int connectionsOf(SseService service) {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        service.bindTo(registry);
        return (int) RequiredSearch.in(registry).gauge().value();
    }

    private Preferences allEnabledSettings() {
        return new Preferences(ON, ON, ON);
    }

    @Nested
    class Subscribe {

        @Test
        void subscribe_WhenNewDevice_RegistersConnection() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);

            assertThat(connectionsOf(sseService)).isEqualTo(1);
        }

        @Test
        void subscribe_WhenSameDeviceHoldsNineStreams_RegistersATenth() throws IOException {
            Long userId = 7L;
            users.add(UsersContract.newUser().id(userId).build());
            UUID deviceId = UUID.randomUUID();
            for (int i = 0; i < ACCOUNT_CAP - 1; i++) {
                sseService.subscribe(userId, deviceId, NO_TOKEN);
            }

            sseService.subscribe(userId, deviceId, NO_TOKEN);

            assertThat(connectionsOf(sseService)).isEqualTo(ACCOUNT_CAP);
        }

        @Test
        void subscribe_WhenTheUserHasASuffix_NamesItsAccountInTheFirstFrame() throws Exception {
            Long userId = 9L;
            users.add(UsersContract.newUser().id(userId).usernameSuffix("ab12c").build());

            SseEmitter emitter = sseService.subscribe(userId, UUID.randomUUID(), NO_TOKEN);

            assertThat(SseStream.framesOf(emitter)).first()
                    .isEqualTo(new SseStream.Frame("connected", "{\"account\":\"ab12c\"}"));
        }

        @Test
        void subscribe_WhenTheStreamOpens_DeclaresAZeroRetryInTheConnectedFrame() throws Exception {
            Long userId = 9L;
            users.add(UsersContract.newUser().id(userId).usernameSuffix("ab12c").build());

            SseEmitter emitter = sseService.subscribe(userId, UUID.randomUUID(), NO_TOKEN);

            assertThat(SseStream.wireOf(emitter))
                    .startsWith("retry:0\nevent:connected\ndata:{\"account\":\"ab12c\"}\n\n");
        }

        @Test
        void subscribe_WhenTheUserDoesNotExist_ThrowsAndRegistersNothing() {
            Long absent = 404L;

            assertRejected(() -> sseService.subscribe(absent, UUID.randomUUID(), NO_TOKEN))
                    .withCode("USER_NOT_FOUND")
                    .isInstanceOf(UserNotFoundException.class);
            assertThat(connectionsOf(sseService)).isZero();
        }

        @Test
        void subscribe_WhenTheSettingsReadFails_PropagatesAndRegistersNothing() {
            DataAccessResourceFailureException failure = new DataAccessResourceFailureException("settings unavailable");
            SseService service = new SseService(objectMapper, userId -> {
                throw failure;
            }, accountProvider, sessions, SAME_THREAD, SPREAD, CLOCK);

            assertThatThrownBy(() -> service.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN)).isSameAs(failure);
            assertThat(connectionsOf(service)).isZero();
        }

        @Test
        void subscribe_WhenMultipleDevices_CountsAll() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);

            assertThat(connectionsOf(sseService)).isEqualTo(2);
        }
    }

    @Nested
    class AccountCap {

        @Test
        void subscribe_WhenTheAccountHoldsTenStreams_RefusesTheEleventhAndKeepsTen() throws IOException {
            for (int i = 0; i < ACCOUNT_CAP; i++) {
                sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            }

            assertThatThrownBy(() -> sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN))
                    .isInstanceOf(SseCapacityExceededException.class)
                    .hasMessage("SSE connection limit reached for account of user " + USER_ID + " (max 10)");
            assertThat(connectionsOf(sseService)).isEqualTo(ACCOUNT_CAP);
        }

        @Test
        void subscribe_WhenOneOfTenStreamsHasEnded_AcceptsANewOne() throws IOException {
            SseEmitter first = sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            for (int i = 1; i < ACCOUNT_CAP; i++) {
                sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            }
            first.complete();
            sseService.sweepSseHeartbeats();

            sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);

            assertThat(connectionsOf(sseService)).isEqualTo(ACCOUNT_CAP);
        }

        @Test
        void subscribe_WhenAnotherAccountHoldsTenStreams_AcceptsThisAccount() throws IOException {
            for (int i = 0; i < ACCOUNT_CAP; i++) {
                sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            }

            sseService.subscribe(OTHER_USER_ID, UUID.randomUUID(), NO_TOKEN);

            assertThat(connectionsOf(sseService)).isEqualTo(ACCOUNT_CAP + 1);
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
                            sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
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
            assertThat(connectionsOf(sseService)).isEqualTo(ACCOUNT_CAP);
        }
    }

    @Nested
    class SendToUser {

        @Test
        void sendToUser_WhenEmitterDead_RemovesConnection() throws IOException {
            UUID deviceId = UUID.randomUUID();
            SseEmitter emitter = sseService.subscribe(USER_ID, deviceId, NO_TOKEN);
            emitter.complete();
            assertThat(connectionsOf(sseService)).isEqualTo(1);

            sseService.sendToUser(USER_ID, SseEventType.NOTIFY_COMMENT, Map.of("k", "v"));

            assertThat(connectionsOf(sseService)).isZero();
        }

        @Test
        void sendToUser_WhenTheUserHasTwoDevices_SendsToBoth() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN).complete();
            sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN).complete();

            sseService.sendToUser(USER_ID, SseEventType.NOTIFY_COMMENT, Map.of("k", "v"));

            assertThat(connectionsOf(sseService)).isZero();
        }

        @Test
        void sendToUser_WhenCommentNotificationsOff_DoesNotSend() throws IOException {
            preferenceProvider.set(USER_ID, new Preferences(OFF, ON, ON));
            SseEmitter emitter = sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            emitter.complete();

            sseService.sendToUser(USER_ID, SseEventType.NOTIFY_COMMENT, Map.of("k", "v"));

            assertThat(connectionsOf(sseService)).isEqualTo(1);
        }

        @Test
        void sendToUser_WhenTheUserHasNoStream_DoesNotSerialise() {
            SseService service = new SseService(mockedMapper, preferenceProvider, accountProvider, sessions, SAME_THREAD, SPREAD, CLOCK);

            service.sendToUser(USER_ID, SseEventType.NOTIFY_COMMENT, Map.of("k", "v"));

            verifyNoInteractions(mockedMapper);
        }

        @Test
        void sendToUser_WhenTheLastStreamHasLeft_DoesNotSerialise() throws IOException {
            when(mockedMapper.writeValueAsString(any())).thenReturn(CONNECTED_DATA);
            SseService service = new SseService(mockedMapper, preferenceProvider, accountProvider, sessions, SAME_THREAD, SPREAD, CLOCK);
            service.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN).complete();
            service.sweepSseHeartbeats();
            clearInvocations(mockedMapper);

            service.sendToUser(USER_ID, SseEventType.NOTIFY_COMMENT, Map.of("k", "v"));

            verifyNoInteractions(mockedMapper);
        }

        @Test
        void sendToUser_WhenSerializationFails_DoesNotThrowNorRemove() throws Exception {
            when(mockedMapper.writeValueAsString(any()))
                    .thenReturn(CONNECTED_DATA)
                    .thenThrow(new JacksonException("boom") {});
            SseService service = new SseService(mockedMapper, preferenceProvider, accountProvider, sessions, SAME_THREAD, SPREAD, CLOCK);
            service.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);

            assertThatCode(() -> service.sendToUser(USER_ID, SseEventType.NOTIFY_COMMENT, Map.of("k", "v")))
                    .doesNotThrowAnyException();
            assertThat(connectionsOf(service)).isEqualTo(1);
        }
    }

    @Nested
    class BroadcastToAll {

        @Test
        void broadcastToAll_WhenAUserMutedTheType_SkipsThatUsersEmitters() throws Exception {
            preferenceProvider.set(USER_ID, new Preferences(ON, ON, OFF));
            SseEmitter muted = sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            SseEmitter other = sseService.subscribe(OTHER_USER_ID, UUID.randomUUID(), NO_TOKEN);

            sseService.broadcastToAll(new SseEnvelope.UserExclusion.None(), SseEventType.NOTIFY_PUBLISHED, Map.of("k", "v"));

            assertThat(SseStream.framesOf(muted)).extracting(SseStream.Frame::event).containsExactly("connected");
            assertThat(SseStream.framesOf(other)).extracting(SseStream.Frame::event)
                    .containsExactly("connected", SseEventType.NOTIFY_PUBLISHED.getValue());
        }

        @Test
        void broadcastToAll_WhenAUserIsExcluded_DoesNotReadTheirPreferences() throws IOException {
            List<Long> read = new CopyOnWriteArrayList<>();
            SseService service = new SseService(objectMapper, userId -> {
                read.add(userId);
                return allEnabledSettings();
            }, accountProvider, sessions, SAME_THREAD, SPREAD, CLOCK);
            service.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            service.subscribe(OTHER_USER_ID, UUID.randomUUID(), NO_TOKEN);
            service.invalidateSettingsCache(USER_ID);
            service.invalidateSettingsCache(OTHER_USER_ID);
            read.clear();

            service.broadcastToAll(new SseEnvelope.UserExclusion.User(USER_ID), SseEventType.NOTIFY_PUBLISHED,
                    Map.of("k", "v"));

            assertThat(read).containsExactly(OTHER_USER_ID);
        }

        @Test
        void broadcastToAll_WhenEmitterDead_RemovesConnection() throws IOException {
            UUID deviceId = UUID.randomUUID();
            SseEmitter emitter = sseService.subscribe(USER_ID, deviceId, NO_TOKEN);
            emitter.complete();
            assertThat(connectionsOf(sseService)).isEqualTo(1);

            sseService.broadcastToAll(new SseEnvelope.UserExclusion.None(), SseEventType.NOTIFY_PUBLISHED, Map.of("k", "v"));

            assertThat(connectionsOf(sseService)).isZero();
        }

        @Test
        void broadcastToAll_WhenAUserIsExcluded_SkipsOnlyThatUsersEmitters() throws Exception {
            Long excludedUser = USER_ID;
            Long otherUser = OTHER_USER_ID;
            SseEmitter excluded = sseService.subscribe(excludedUser, UUID.randomUUID(), NO_TOKEN);
            SseEmitter other = sseService.subscribe(otherUser, UUID.randomUUID(), NO_TOKEN);

            sseService.broadcastToAll(new SseEnvelope.UserExclusion.User(excludedUser), SseEventType.NOTIFY_PUBLISHED,
                    Map.of("k", "v"));

            assertThat(SseStream.framesOf(excluded)).extracting(SseStream.Frame::event).containsExactly("connected");
            assertThat(SseStream.framesOf(other)).extracting(SseStream.Frame::event)
                    .containsExactly("connected", SseEventType.NOTIFY_PUBLISHED.getValue());
        }

        @Test
        void broadcastToAll_WhenSerializationFails_DoesNotThrow() throws Exception {
            when(mockedMapper.writeValueAsString(any()))
                    .thenReturn(CONNECTED_DATA)
                    .thenThrow(new JacksonException("boom") {});
            SseService service = new SseService(mockedMapper, preferenceProvider, accountProvider, sessions, SAME_THREAD, SPREAD, CLOCK);
            service.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);

            assertThatCode(() -> service.broadcastToAll(null, SseEventType.NOTIFY_PUBLISHED, Map.of("k", "v")))
                    .doesNotThrowAnyException();
            assertThat(connectionsOf(service)).isEqualTo(1);
        }
    }

    @Nested
    class SweepSseHeartbeats {

        @Test
        void sweepSseHeartbeats_WhenEmitterDead_RemovesConnection() throws IOException {
            SseEmitter emitter = sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            emitter.complete();
            assertThat(connectionsOf(sseService)).isEqualTo(1);

            sseService.sweepSseHeartbeats();

            assertThat(connectionsOf(sseService)).isZero();
        }

        @Test
        void sweepSseHeartbeats_WhenEmitterLive_KeepsConnection() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);

            sseService.sweepSseHeartbeats();

            assertThat(connectionsOf(sseService)).isEqualTo(1);
        }
    }

    @Nested
    class CleanupZombieConnections {

        @Test
        void cleanupZombieConnections_WhenEmitterDead_RemovesConnection() throws IOException {
            SseEmitter emitter = sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);
            emitter.complete();
            assertThat(connectionsOf(sseService)).isEqualTo(1);

            sseService.cleanupZombieConnections();

            assertThat(connectionsOf(sseService)).isZero();
        }

        @Test
        void cleanupZombieConnections_WhenEmitterLive_KeepsConnection() throws IOException {
            sseService.subscribe(USER_ID, UUID.randomUUID(), NO_TOKEN);

            sseService.cleanupZombieConnections();

            assertThat(connectionsOf(sseService)).isEqualTo(1);
        }
    }

    @Nested
    class EndSessionStreams {

        private final UUID d1 = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
        private final UUID d2 = UUID.fromString("00000000-0000-0000-0000-0000000000d2");

        @Test
        void endSessionStreams_WhenScopedToADevice_EndsThatDevicesStreamsOnly() throws IOException {
            SseEmitter first = sseService.subscribe(USER_ID, d1, NO_TOKEN);
            SseEmitter second = sseService.subscribe(USER_ID, d1, NO_TOKEN);
            SseEmitter other = sseService.subscribe(USER_ID, d2, NO_TOKEN);

            List<String> lines = endedLines(() ->
                    sseService.endSessionStreams(USER_ID, new SseEnvelope.Scope.Device(d1)));

            assertCompleted(first);
            assertCompleted(second);
            assertThatCode(() -> other.send(SseEmitter.event().comment("open"))).doesNotThrowAnyException();
            assertThat(connectionsOf(sseService)).isEqualTo(1);
            assertThat(lines).hasSize(2).allMatch(line -> line.contains("device=" + d1 + " cause=SESSION_ENDED"));
        }

        @Test
        void endSessionStreams_WhenScopedToEveryDevice_EndsAllAndDropsTheCachedSettings() throws IOException {
            SseEmitter first = sseService.subscribe(USER_ID, d1, NO_TOKEN);
            SseEmitter second = sseService.subscribe(USER_ID, d1, NO_TOKEN);
            SseEmitter third = sseService.subscribe(USER_ID, d2, NO_TOKEN);

            sseService.endSessionStreams(USER_ID, new SseEnvelope.Scope.EveryDevice());

            assertCompleted(first);
            assertCompleted(second);
            assertCompleted(third);
            assertThat(connectionsOf(sseService)).isZero();
            preferenceProvider.set(USER_ID, new Preferences(OFF, ON, ON));
            sseService.subscribe(USER_ID, d1, NO_TOKEN).complete();
            sseService.sendToUser(USER_ID, SseEventType.NOTIFY_COMMENT, Map.of("k", "v"));
            assertThat(connectionsOf(sseService))
                    .as("a send under the stale cached ON would have found the completed stream and removed it")
                    .isEqualTo(1);
        }

        @Test
        void endSessionStreams_WhenAnotherUserHoldsTheSameDevice_LeavesTheirStreamOpen() throws IOException {
            sseService.subscribe(USER_ID, d1, NO_TOKEN);
            SseEmitter others = sseService.subscribe(OTHER_USER_ID, d1, NO_TOKEN);

            sseService.endSessionStreams(USER_ID, new SseEnvelope.Scope.Device(d1));

            assertThatCode(() -> others.send(SseEmitter.event().comment("open"))).doesNotThrowAnyException();
            assertThat(connectionsOf(sseService)).isEqualTo(1);
        }

        @Test
        void endSessionStreams_WhenTheUserHoldsNoStreamHere_DoesNothing() {
            List<String> lines = endedLines(() ->
                    sseService.endSessionStreams(USER_ID, new SseEnvelope.Scope.EveryDevice()));

            assertThat(lines).isEmpty();
            assertThat(connectionsOf(sseService)).isZero();
        }

        private void assertCompleted(SseEmitter emitter) {
            assertThatThrownBy(() -> emitter.send(SseEmitter.event().comment("after")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("has already completed");
        }

        private List<String> endedLines(Runnable action) {
            return LogCapture.during(action, Level.INFO, AbstractSseService.class).stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .filter(line -> line.startsWith("SSE ended"))
                    .toList();
        }
    }

    @Nested
    class SubscribeAfterSessionEnd {

        private final UUID device = UUID.fromString("00000000-0000-0000-0000-0000000000d3");

        @Test
        void subscribe_WhenTheSessionWasRevokedMeanwhile_RegistersThenEndsTheStream() {
            String access = sessions.issueAccess(USER_ID);
            String refresh = sessions.issueRefresh(USER_ID);
            sessions.logOutBrowser(access, refresh);

            List<String> lines = streamLines(() -> {
                SseEmitter emitter = sseService.subscribe(USER_ID, device,
                        new StreamSessionProvider.PresentedTokens.Both(access, refresh));

                assertThatThrownBy(() -> emitter.send(SseEmitter.event().comment("after")))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("has already completed");
            });

            assertThat(lines).hasSize(2);
            assertThat(lines.get(0)).startsWith("SSE subscribed: stream=user key=" + USER_ID);
            assertThat(lines.get(1)).contains("device=" + device + " cause=SESSION_ENDED");
            assertThat(connectionsOf(sseService)).isZero();
        }

        @Test
        void subscribe_WhenTheSessionIsLive_KeepsTheStreamOpen() throws IOException {
            sessions.logOutBrowser(sessions.issueAccess(OTHER_USER_ID), sessions.issueRefresh(OTHER_USER_ID));

            SseEmitter emitter = sseService.subscribe(USER_ID, device, new StreamSessionProvider.PresentedTokens.Both(
                    sessions.issueAccess(USER_ID), sessions.issueRefresh(USER_ID)));

            assertThatCode(() -> emitter.send(SseEmitter.event().comment("open"))).doesNotThrowAnyException();
            assertThat(connectionsOf(sseService)).isEqualTo(1);
        }

        @Test
        void subscribe_WhenARotationAdmittedItAfterItsBrowserLoggedOut_EndsTheStream() {
            String presented = sessions.issueRefresh(USER_ID);
            String successor = sessions.rotate(presented);
            sessions.logOutBrowser(sessions.issueAccess(USER_ID), successor);

            List<String> lines = streamLines(() -> sseService.subscribe(USER_ID, device,
                    new StreamSessionProvider.PresentedTokens.Both(sessions.issueExpiredAccess(USER_ID), presented)));

            assertThat(lines).last().asString().contains("device=" + device + " cause=SESSION_ENDED");
            assertThat(connectionsOf(sseService)).isZero();
        }

        @Test
        void subscribe_WhenARotationAdmittedItAndNoSessionEnded_KeepsTheStreamOpen() throws IOException {
            String presented = sessions.issueRefresh(USER_ID);
            sessions.rotate(presented);

            SseEmitter emitter = sseService.subscribe(USER_ID, device,
                    new StreamSessionProvider.PresentedTokens.Both(sessions.issueExpiredAccess(USER_ID), presented));

            assertThatCode(() -> emitter.send(SseEmitter.event().comment("open"))).doesNotThrowAnyException();
            assertThat(connectionsOf(sseService)).isEqualTo(1);
        }

        @Test
        void subscribe_WhenTheSessionIsAsked_FindsTheStreamAlreadyRegistered() throws IOException {
            AtomicReference<SseService> service = new AtomicReference<>();
            List<Integer> registeredWhenAsked = new ArrayList<>();
            service.set(new SseService(objectMapper, preferenceProvider, accountProvider, token -> {
                registeredWhenAsked.add(connectionsOf(service.get()));
                return StreamSessionProvider.StreamSessionOutcome.LIVE;
            }, SAME_THREAD, SPREAD, CLOCK));

            service.get().subscribe(USER_ID, device, NO_TOKEN);

            assertThat(registeredWhenAsked).containsExactly(1);
        }

        private List<String> streamLines(ThrowingRunnable action) {
            return LogCapture.during(() -> {
                try {
                    action.run();
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            }, Level.INFO, AbstractSseService.class).stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .filter(line -> line.startsWith("SSE "))
                    .toList();
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws IOException;
    }
}
