package org.danteplanner.backend.shared.sse;

import java.util.concurrent.CountDownLatch;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.task.TaskExecutor;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.support.Hang;

class SseHeartbeatWorkerConfigTest {

    @Test
    void sseHeartbeatWorker_WhenTheContextClosedEventHasReachedIt_StillRunsADrainTask() {
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(SseHeartbeatWorkerConfig.class)) {
            TaskExecutor worker = context.getBean(SseHeartbeatWorkerConfig.SSE_HEARTBEAT_WORKER, TaskExecutor.class);
            context.publishEvent(new ContextClosedEvent(context));
            CountDownLatch ran = new CountDownLatch(1);

            worker.execute(ran::countDown);

            Hang.await(ran, "a drain task handed to the worker after the context began closing");
        }
    }
}
