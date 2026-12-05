package org.danteplanner.backend.shared.sse;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.support.Hang;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

class SseFanOutDispatchTest {

    @Test
    void execute_WhenTheHandlersAreOpen_RunsTheMessage() {
        ExecutorService handlers = new SseSubscriberConfig().sseFanOutHandlers();
        CountDownLatch ran = new CountDownLatch(1);

        new SseFanOutDispatch(handlers).execute(ran::countDown);

        Hang.await(ran, "the dispatched message");
        handlers.close();
    }

    @Test
    void execute_WhenTheHandlersAreClosed_DropsTheMessageWithoutThrowing() {
        ExecutorService handlers = new SseSubscriberConfig().sseFanOutHandlers();
        handlers.close();
        AtomicBoolean ran = new AtomicBoolean();

        assertThatCode(() -> new SseFanOutDispatch(handlers).execute(() -> ran.set(true)))
                .doesNotThrowAnyException();
        assertThat(ran).isFalse();
    }

    @Test
    void execute_WhenTheHandlersRejectWhileOpen_RethrowsTheRejection() {
        CountDownLatch release = new CountDownLatch(1);
        ThreadPoolExecutor full = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>());
        try {
            full.execute(() -> Hang.await(release, "the test releasing the busy handler"));

            Throwable failure = catchThrowable(() -> new SseFanOutDispatch(full).execute(() -> { }));

            assertThat(failure).isInstanceOf(RejectedExecutionException.class);
        } finally {
            release.countDown();
            full.shutdown();
        }
    }
}
