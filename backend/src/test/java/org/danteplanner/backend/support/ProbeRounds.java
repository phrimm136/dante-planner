package org.danteplanner.backend.support;

import java.util.function.BooleanSupplier;

import org.danteplanner.backend.shared.config.ReadSourceHealthProbe;
import org.danteplanner.backend.shared.redis.RedisRoleProbe;

public final class ProbeRounds {

    private ProbeRounds() {
    }

    public static void run(RedisRoleProbe probe, int rounds) {
        for (int round = 0; round < rounds; round++) {
            round(probe);
        }
    }

    public static void until(RedisRoleProbe probe, BooleanSupplier reached, String what) {
        Hang.until(() -> {
            round(probe);
            return reached.getAsBoolean();
        }, what);
    }

    public static void run(ReadSourceHealthProbe probe, int rounds) {
        for (int round = 0; round < rounds; round++) {
            round(probe);
        }
    }

    public static void until(ReadSourceHealthProbe probe, BooleanSupplier reached, String what) {
        Hang.until(() -> {
            round(probe);
            return reached.getAsBoolean();
        }, what);
    }

    private static void round(RedisRoleProbe probe) {
        synchronized (probe) {
            probe.probe();
        }
    }

    private static void round(ReadSourceHealthProbe probe) {
        synchronized (probe) {
            probe.probe();
        }
    }
}
