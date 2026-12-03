package org.danteplanner.backend.planner.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.danteplanner.backend.planner.service.RedisViewRecorder;
import org.danteplanner.backend.planner.service.ViewFlushBatchRetentionService;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Component
@RequiredArgsConstructor
@Slf4j
public class ViewFlushBatchCleanupJob {

    private final RedisViewRecorder redisViewRecorder;
    private final ViewFlushBatchRetentionService retentionService;

    @Scheduled(cron = "0 0 5 * * *")
    @SchedulerLock(name = "cleanupAppliedViewBatches", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void cleanupAppliedBatches() {
        Set<String> members;
        try {
            members = redisViewRecorder.leftoverBatchIds();
        } catch (DataAccessException e) {
            log.warn("View batch cleanup skipped: view store unavailable", e);
            return;
        }
        retentionService.purgeExpired(batchIds(members));
    }

    private static Set<UUID> batchIds(Set<String> members) {
        return members.stream()
                .flatMap(member -> {
                    try {
                        return Stream.of(UUID.fromString(member));
                    } catch (IllegalArgumentException e) {
                        return Stream.empty();
                    }
                })
                .collect(Collectors.toUnmodifiableSet());
    }
}
