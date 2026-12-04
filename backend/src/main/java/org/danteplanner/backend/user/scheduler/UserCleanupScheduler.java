package org.danteplanner.backend.user.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.service.UserAccountLifecycleService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * <p>Multi-pod safe: {@code @SchedulerLock} over the shared auth Redis lock store ensures
 * the job fires once across the fleet, not once per pod.</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class UserCleanupScheduler {

    private final UserRepository userRepository;
    private final UserAccountLifecycleService lifecycleService;
    private final Clock clock;

    @Scheduled(cron = "${app.user.cleanup.cron:0 0 3 * * *}")
    @SchedulerLock(name = "cleanupExpiredUsers", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void cleanupExpiredUsers() {
        log.info("Starting scheduled user cleanup job");

        Instant cutoff = clock.instant();
        List<Long> candidateIds = userRepository.findByPermanentDeleteScheduledAtBefore(cutoff)
                .stream()
                .map(User::getId)
                .toList();

        if (candidateIds.isEmpty()) {
            log.info("No expired users to clean up");
            return;
        }

        log.info("Found {} expired users to hard-delete", candidateIds.size());

        int successCount = 0;
        int skippedCount = 0;
        int failureCount = 0;

        for (Long userId : candidateIds) {
            try {
                switch (lifecycleService.performHardDelete(userId, cutoff)) {
                    case PURGED -> {
                        successCount++;
                        log.info("Hard-deleted user {}", userId);
                    }
                    case NO_LONGER_ELIGIBLE -> {
                        skippedCount++;
                        log.info("Skipped user {}: no longer eligible for deletion", userId);
                    }
                }
            } catch (RuntimeException e) {
                failureCount++;
                log.error("Failed to hard-delete user {}: {}", userId, e.getMessage(), e);
            }
        }

        log.info("Completed user cleanup job: {} deleted, {} skipped, {} failed",
                successCount, skippedCount, failureCount);
    }
}
