package org.danteplanner.backend.shared.sse;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.MethodParameter;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import org.junit.jupiter.api.Test;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.core.instrument.search.RequiredSearch;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

import org.danteplanner.backend.shared.config.DeviceId;
import org.danteplanner.backend.shared.controller.SseController;
import org.danteplanner.backend.shared.exception.ApiExceptionHandler;
import org.danteplanner.backend.shared.exception.StreamLifecycleExceptionAdvice;
import org.danteplanner.backend.shared.security.Viewer;
import org.danteplanner.backend.shared.util.CookieUtils;
import org.danteplanner.backend.support.FakeStreamSessions;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LogCapture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;
import static org.danteplanner.backend.shared.dto.NotificationSetting.ON;
import static org.danteplanner.backend.shared.dto.NotificationSetting.OFF;

class SseSubscribeDrainRaceTest {

    private static final Long USER_ID = 7L;
    private static final UUID DEVICE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
    private static final NotificationPreferenceProvider.Preferences PREFERENCES =
            new NotificationPreferenceProvider.Preferences(ON, ON, OFF);

    @Test
    void subscribe_WhenTheDrainLandsDuringThePreferenceLookup_DoesNotThrow() throws ExecutionException {
        DrainRace race = new DrainRace();

        assertThatCode(() -> race.subscribed = race.service.subscribe(USER_ID, DEVICE_ID, new StreamSessionProvider.PresentedTokens.NoToken()))
                .as("a subscribe the shutdown drain overtakes after registration")
                .doesNotThrowAnyException();

        Hang.ended(race.drain(), "the drain thread, once the preference lookup it waited on returned");
        assertThatThrownBy(() -> race.subscribed.send(SseEmitter.event().comment("heartbeat")))
                .as("the racing subscription's emitter, completed by the drain")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already completed");
        assertThat(race.connections()).isZero();
    }

    @Test
    void subscribeRequest_WhenTheDrainLandsDuringThePreferenceLookup_IsNotAnUnexpectedError() throws Exception {
        DrainRace race = new DrainRace();
        ApiExceptionHandler apiExceptionHandler = new ApiExceptionHandler();
        MockMvc mockMvc = standaloneSetup(new SseController(race.service, new CookieUtils(false, "", "Lax")))
                .setControllerAdvice(apiExceptionHandler, new StreamLifecycleExceptionAdvice())
                .setCustomArgumentResolvers(new FixedMember(), new FixedDevice())
                .build();

        List<ILoggingEvent> errors;
        MockHttpServletResponse response;
        try (LogCapture capture = LogCapture.onThisThread(ApiExceptionHandler.class)) {
            response = mockMvc.perform(get("/api/sse/subscribe").accept(MediaType.TEXT_EVENT_STREAM))
                    .andReturn().getResponse();
            errors = capture.at(Level.ERROR);
        }

        assertThat(errors.stream().map(SseSubscribeDrainRaceTest::describe).toList())
                .as("errors logged; response status=%d contentType=%s body=%s",
                        response.getStatus(), response.getContentType(), response.getContentAsString())
                .isEmpty();
        Hang.ended(race.drain(), "the drain thread, once the preference lookup it waited on returned");
        assertThat(race.connections()).isZero();
    }

    private static String describe(ILoggingEvent event) {
        return event.getFormattedMessage()
                + (event.getThrowableProxy() == null ? ""
                        : " <- " + event.getThrowableProxy().getClassName()
                                + ": " + event.getThrowableProxy().getMessage());
    }

    private static final class DrainRace {

        private final SseService service = new SseService(JsonMapper.builder().build(), this::lookUp, id -> "ab12c", new FakeStreamSessions(),
                new SyncTaskExecutor(), new UniformStreamSpread(), SseShutdownDrainTest.FIXED_CLOCK);
        private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
        private final CompletableFuture<Thread> drain = new CompletableFuture<>();
        private SseEmitter subscribed;

        private DrainRace() {
            service.bindTo(registry);
        }

        private NotificationPreferenceProvider.Preferences lookUp(Long userId) {
            Thread closing = new Thread(() -> {
                try (GenericApplicationContext context = new GenericApplicationContext()) {
                    service.onApplicationEvent(new ContextClosedEvent(context));
                }
            }, "drain-during-lookup");
            drain.complete(closing);
            closing.start();
            Hang.until(() -> connections() == 0,
                    "the drain taking the racing entry out of the registry");
            return PREFERENCES;
        }

        private double connections() {
            return RequiredSearch.in(registry).gauge().value();
        }

        private Thread drain() throws ExecutionException {
            return Hang.get(drain, "the preference lookup starting the drain");
        }
    }

    private static final class FixedMember implements HandlerMethodArgumentResolver {

        @Override
        public boolean supportsParameter(MethodParameter parameter) {
            return parameter.getParameterType() == Viewer.Member.class;
        }

        @Override
        public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
            return new Viewer.Member(USER_ID);
        }
    }

    private static final class FixedDevice implements HandlerMethodArgumentResolver {

        @Override
        public boolean supportsParameter(MethodParameter parameter) {
            return parameter.hasParameterAnnotation(DeviceId.class);
        }

        @Override
        public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
            return DEVICE_ID;
        }
    }
}
