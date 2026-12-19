package com.cinx.learning.catalog.application;

import com.cinx.common.utils.BusinessTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every night: AI builds nobody attached, and that ended over 30 days ago, go with their files (BR-AIC-21). */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiLessonBuildPurgeJob {
    private final IAiLessonBuildService builds;

    @Scheduled(cron = "0 */15 * * * *")
    public void sweep() {
        int swept = builds.sweepStuck();
        if (swept > 0) {
            log.warn("Closed {} AI lesson builds the render worker stopped reporting on", swept);
        }
    }

    @Scheduled(cron = "0 30 3 * * *", zone = BusinessTime.ZONE_ID)
    public void run() {
        int purged = builds.purgeExpired();
        if (purged > 0) {
            log.info("Purged {} expired AI lesson builds", purged);
        }
    }
}
