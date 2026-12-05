package org.danteplanner.backend.shared.sse;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import lombok.extern.slf4j.Slf4j;

@Slf4j
final class SseFanOutDispatch implements Executor {

    private final ExecutorService handlers;

    SseFanOutDispatch(ExecutorService handlers) {
        this.handlers = handlers;
    }

    @Override
    public void execute(Runnable message) {
        try {
            handlers.execute(message);
        } catch (RejectedExecutionException rejected) {
            if (!handlers.isShutdown()) {
                throw rejected;
            }
            log.debug("SSE fan-out message dropped: the subscription has stopped", rejected);
        }
    }
}
