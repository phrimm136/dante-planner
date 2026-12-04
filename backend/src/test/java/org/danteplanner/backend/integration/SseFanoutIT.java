package org.danteplanner.backend.integration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.servlet.http.Cookie;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.danteplanner.backend.auth.token.JwtTokenService;
import org.danteplanner.backend.comment.dto.CreateCommentRequest;
import org.danteplanner.backend.comment.dto.CreateCommentResponse;
import org.danteplanner.backend.comment.service.CommentCommandService;
import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.shared.entity.SseEventType;
import org.danteplanner.backend.shared.sse.ServerEventType;
import org.danteplanner.backend.shared.sse.SseChannel;
import org.danteplanner.backend.shared.sse.SseChannelSender;
import org.danteplanner.backend.shared.sse.SsePublisher;
import org.danteplanner.backend.shared.sse.SseService;
import org.danteplanner.backend.shared.security.CsrfDoubleSubmitFilter;
import org.danteplanner.backend.shared.sse.SuspensionType;
import org.danteplanner.backend.support.AuthCookies;
import org.danteplanner.backend.support.CsrfMockMvcSupport;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.SseStream;
import org.danteplanner.backend.support.SseTopicRecorder;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.dto.UpdateUserSettingsRequest;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.service.UserSettingsService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Cross-node SSE fan-out over Redis pub/sub.
 *
 * <p>Models a Seoul-style pod that publishes to the Oregon Redis <b>primary</b> yet subscribes to
 * its <b>local</b> Redis: an event published on the primary via {@link SsePublisher} must reach the
 * subscriber listening on the local endpoint and be dispatched to this node's {@link SseService}
 * carrying the payload — true fan-out with no sticky sessions, and no notify-then-refetch (the
 * recipient patches its cache from the payload).</p>
 *
 * <p>The harness reuses {@link CausalHarnessSupport}'s full app context (MySQL primary/replica +
 * {@code AUTH_REDIS}). The publisher targets the primary (bound to {@code redis.auth.*}); the
 * subscriber binds to the distinct {@code redis.sse-local.*} endpoint. Both point at the same
 * {@code AUTH_REDIS} container: the code contract (publish via the primary factory, subscribe via a
 * distinct sse-local factory, fan out to local emitters) is proven; replication propagation is a
 * Redis deployment guarantee, out of scope.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class SseFanoutIT extends CausalHarnessSupport {


    @DynamicPropertySource
    static void sseLocalRedis(DynamicPropertyRegistry registry) {
        registry.add("redis.sse-local.host", AUTH_REDIS::getRedisHost);
        registry.add("redis.sse-local.port", AUTH_REDIS::getRedisPort);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private SsePublisher ssePublisher;

    @Autowired
    private SseChannelSender sseChannelSender;

    @Autowired
    private CommentCommandService commentCommandService;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private UserSettingsService userSettingsService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    @Qualifier("sseLocalRedisConnectionFactory")
    private RedisConnectionFactory sseConnectionFactory;

    @Test
    void fanout_WhenPublishedOnPrimary_DeliveredToLocalEmitterWithPayload() {
        User user = user("sse-fanout");
        String entityId = "planner-" + UUID.randomUUID();
        Map<String, Object> payload = Map.of("plannerId", entityId, "title", "Refactored deck");

        try (SseStream stream = SseStream.user(port, session(user))) {
            ssePublisher.publishUserEvent(user.getId(), SseEventType.COMMENT_ADDED, entityId, payload);

            assertThat(stream.next(SseEventType.COMMENT_ADDED.getValue())).contains(entityId);
        }
    }

    @Test
    void subscribe_WhenAMemberOpensTheUserStream_NamesTheirAccountInTheConnectedFrame() {
        User user = user("sse-connected-account");

        try (SseStream stream = SseStream.user(port, session(user))) {
            assertThat(json(stream.connected()))
                    .isEqualTo(objectMapper.createObjectNode().put("account", user.getUsernameSuffix()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"excludeDeviceId\":null",
            "\"excludeDeviceId\":\"88888888-9999-4aaa-8bbb-cccccccccccc\"",
            "\"slotThisReleaseDoesNotName\":\"x\"",
    })
    void userEnvelope_WhenAnotherReleaseAddsASlot_IsDeliveredToTheDeviceItNames(String slot) {
        User user = user("sse-other-release");
        UUID namedDevice = UUID.fromString("88888888-9999-4aaa-8bbb-cccccccccccc");
        String entityId = "planner-" + UUID.randomUUID();
        String envelope = "{\"type\":\"" + SseEventType.COMMENT_ADDED.getValue() + "\",\"userId\":" + user.getId()
                + ",\"entityId\":\"" + entityId + "\"," + slot + ",\"payload\":{\"plannerId\":\"" + entityId + "\"}}";

        try (SseStream stream = SseStream.user(port, session(user, namedDevice))) {
            sseChannelSender.send(SseChannel.USER.topic(), envelope);

            assertThat(stream.next(SseEventType.COMMENT_ADDED.getValue())).contains(entityId);
        }
    }

    @Test
    void sseBroadcastCrossPod_WhenPublishedOnPrimary_DeliveredWithRawPayload() {
        User recipient = user("sse-broadcast-recipient");
        enableNewPublicationNotices(recipient);
        User author = user("sse-broadcast-author");
        String plannerId = "planner-broadcast-" + UUID.randomUUID();
        Map<String, Object> payload = Map.of("plannerId", plannerId, "plannerTitle", "Cross-pod build");

        try (SseStream stream = SseStream.user(port, session(recipient))) {
            ssePublisher.publishBroadcast(author.getId(), SseEventType.NOTIFY_PUBLISHED, payload);

            JsonNode data = json(stream.next(SseEventType.NOTIFY_PUBLISHED.getValue(),
                    names(plannerId)));
            assertThat(data.path("plannerId").asString()).isEqualTo(plannerId);
            assertThat(data.has("excludeUserId")).isFalse();
        }
    }

    @Test
    void sseSuspensionCrossPod_WhenPublishedOnPrimary_DeliveredToSuspendedUser() {
        User suspended = user("sse-suspended");

        try (SseStream stream = SseStream.user(port, session(suspended))) {
            ssePublisher.publishAccountSuspended(suspended.getId(), "spam", SuspensionType.BAN, 0);

            JsonNode data = json(stream.next(SseEventType.ACCOUNT_SUSPENDED.getValue()));
            assertThat(data.path("suspensionType").asString()).isEqualTo("BAN");
        }
    }

    @Test
    void settingsInvalidate_WhenPublishedOnPrimary_InvalidatesLocalSettingsCache() {
        User user = user("sse-settings");
        User author = user("sse-settings-author");
        String plannerId = "planner-settings-" + UUID.randomUUID();

        try (SseStream stream = SseStream.user(port, session(user))) {
            enableNewPublicationNotices(user);

            ssePublisher.publishSettingsInvalidation(user.getId());

            Hang.until(() -> {
                ssePublisher.publishBroadcast(author.getId(), SseEventType.NOTIFY_PUBLISHED,
                        Map.of("plannerId", plannerId, "plannerTitle", "Settings probe"));
                return stream.received(SseEventType.NOTIFY_PUBLISHED.getValue(), names(plannerId));
            }, "a publication notice reaching the stream, which caches the preferences it registered with "
                    + "until the invalidation drops that cache");
        }
    }

    @Test
    void commentFanout_WhenPublishedOnPrimary_DeliveredToCommentSubscribersWithPayload() {
        User owner = user("sse-comment-fanout-owner");
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
        String commentId = "comment-" + UUID.randomUUID();
        Map<String, Object> payload = Map.of("commentId", commentId, "body", "nice deck");

        try (SseStream stream = SseStream.comments(port, planner.id(), session(owner))) {
            ssePublisher.publishCommentEvent(planner.id(), SseEventType.COMMENT_ADDED, commentId, null, payload);

            assertThat(stream.next(SseEventType.COMMENT_ADDED.getValue())).contains(commentId);
        }
    }

    @Test
    void createComment_WhenWritePathRuns_FansOutToEverySubscriberButTheCommenter() {
        User owner = user("sse-comment-owner");
        StoredPlanner planner = TestDataFactory.createTestPlanner(plannerSeeds, owner, true);
        User commenter = user("sse-comment");
        User markerAuthor = user("sse-comment-marker");
        UUID plannerId = planner.id();

        try (SseStream commenterStream = SseStream.comments(port, plannerId, session(commenter));
             SseStream stream = SseStream.comments(port, plannerId, session(owner))) {
            CreateCommentResponse own = commentCommandService.createComment(
                    plannerId,
                    commenter.getId(),
                    UUID.randomUUID(),
                    new CreateCommentRequest("Great deck, thanks for sharing", null));

            assertThat(stream.next(SseEventType.COMMENT_ADDED.getValue(), entity(own.id())))
                    .contains(plannerId.toString());

            CreateCommentResponse marker = commentCommandService.createComment(
                    plannerId,
                    markerAuthor.getId(),
                    UUID.randomUUID(),
                    new CreateCommentRequest("A later comment from someone else", null));

            assertThat(json(commenterStream.next(SseEventType.COMMENT_ADDED.getValue()))
                    .path("entityId").asString())
                    .as("a planner's subscribers are sent to in registration order, and the commenter's "
                            + "stream registered before the owner's, so its own comment would precede this one")
                    .isEqualTo(marker.id().toString());
        }
    }

    @Test
    void settingsSave_WhenAStreamIsOpen_SendsTheClientNoSettingsEvent() throws Exception {
        User user = user("sse-settings-quiet");
        String entityId = "planner-" + UUID.randomUUID();

        try (SseTopicRecorder recorder = SseTopicRecorder.open(sseConnectionFactory, objectMapper);
             SseStream stream = SseStream.user(port, session(user))) {
            assertThat(saveSettings(user, "{\"notifyComments\":false}")).isEqualTo(200);
            recorder.awaitUserEvents(user.getId(), ServerEventType.SETTINGS_INVALIDATED, Duration.ofSeconds(10));

            ssePublisher.publishUserEvent(user.getId(), SseEventType.COMMENT_ADDED, entityId,
                    Map.of("plannerId", entityId));

            List<SseStream.Frame> frames = stream.framesThrough(SseEventType.COMMENT_ADDED.getValue(),
                    data -> data.contains(entityId));
            assertThat(frames).extracting(SseStream.Frame::event).doesNotContain("settings:invalidated");
            assertThat(frames.getLast().data()).contains(entityId);
        }
    }

    @Test
    void logout_WhenTheBrowserHoldsAnOpenStream_EndsItAndRefusesTheReconnect() throws Exception {
        Cookie[] session = session(user("sse-logout"));

        try (SseStream stream = SseStream.user(port, session)) {
            assertThat(send(session, "POST", "/api/auth/logout", HttpRequest.BodyPublishers.noBody())).isEqualTo(204);

            stream.awaitEnd();
        }
        assertThat(subscribeStatus(session)).isEqualTo(401);
    }

    @Test
    void logoutAll_WhenAStreamIsOpen_EndsItAndRefusesTheReconnect() throws Exception {
        Cookie[] session = session(user("sse-logout-all"));

        try (SseStream stream = SseStream.user(port, session)) {
            assertThat(send(session, "POST", "/api/auth/logout-all", HttpRequest.BodyPublishers.noBody()))
                    .isEqualTo(204);

            stream.awaitEnd();
        }
        assertThat(subscribeStatus(session)).isEqualTo(401);
    }

    private int subscribeStatus(Cookie[] session) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/sse/subscribe"))
                .header("Cookie", cookieHeader(Arrays.stream(session)))
                .header("Accept", "text/event-stream")
                .GET()
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private int saveSettings(User user, String body) throws Exception {
        return send(session(user), "PUT", "/api/user/settings", HttpRequest.BodyPublishers.ofString(body));
    }

    private int send(Cookie[] session, String method, String path, HttpRequest.BodyPublisher body)
            throws Exception {
        MockHttpServletRequest csrf = CsrfMockMvcSupport.withCsrf().postProcessRequest(new MockHttpServletRequest());
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Cookie", cookieHeader(Stream.concat(Arrays.stream(session), Arrays.stream(csrf.getCookies()))))
                .header("Content-Type", "application/json")
                .header(CsrfDoubleSubmitFilter.CSRF_HEADER, csrf.getHeader(CsrfDoubleSubmitFilter.CSRF_HEADER))
                .method(method, body)
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private static String cookieHeader(Stream<Cookie> cookies) {
        return cookies.map(cookie -> cookie.getName() + "=" + cookie.getValue()).collect(Collectors.joining("; "));
    }

    private User user(String prefix) {
        return TestDataFactory.createTestUser(userRepository, prefix + "-" + UUID.randomUUID() + "@example.com");
    }

    private Cookie[] session(User user) {
        return session(user, UUID.randomUUID());
    }

    private Cookie[] session(User user, UUID deviceId) {
        return AuthCookies.session(TestDataFactory.generateAccessToken(jwtTokenService, user), deviceId);
    }

    private void enableNewPublicationNotices(User user) {
        userSettingsService.updateSettings(user.getId(), new UpdateUserSettingsRequest(null, null, null, true));
    }

    private Predicate<String> entity(UUID entityId) {
        return data -> entityId.toString().equals(json(data).path("entityId").asString());
    }

    private Predicate<String> names(String plannerId) {
        return data -> plannerId.equals(json(data).path("plannerId").asString());
    }

    private JsonNode json(String data) {
        try {
            return objectMapper.readTree(data);
        } catch (JacksonException e) {
            throw new AssertionError("the frame data is not JSON: " + data, e);
        }
    }
}
