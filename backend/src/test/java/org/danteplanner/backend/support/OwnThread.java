package org.danteplanner.backend.support;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class OwnThread {

    private OwnThread() {
    }

    public static <T> CompletableFuture<T> supply(Supplier<T> task) {
        return CompletableFuture.supplyAsync(task, OwnThread::start);
    }

    public static CompletableFuture<Void> run(Runnable task) {
        return CompletableFuture.runAsync(task, OwnThread::start);
    }

    public static void start(Runnable task) {
        Thread.ofPlatform().daemon().name("own-thread").start(task);
    }
}
