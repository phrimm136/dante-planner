package org.danteplanner.backend.support;

import java.lang.ref.WeakReference;

/**
 * The one place a test asks for a garbage collection. The test JVM is shared by every class a fork
 * runs at once and each explicit collection pauses all of them, so a test collects once, until a
 * weak reference of its own is cleared, and never in a loop.
 */
public final class Garbage {

    private Garbage() {
    }

    public static void collect() {
        WeakReference<Object> canary = new WeakReference<>(new Object());
        Hang.until(() -> {
            System.gc();
            return canary.refersTo(null);
        }, "a collection clearing a weak reference");
    }
}
