package com.personal.rebooked.assistant;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Nightly: delete silent sessions past their retention, and chat photos nobody kept (§25e, §25f). */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantCleanupJob {
    private final AssistantSessionService sessions;

    @Scheduled(cron = "${assistant.cleanup-cron:0 30 4 * * *}", zone = "Africa/Lagos")
    public void run() {
        try {
            int stale = sessions.deleteStale();
            int photos = sessions.deleteOldPhotos();
            log.info("Assistant clean-up: {} stale chats deleted, {} old chat photos checked", stale, photos);
        } catch (Exception e) {
            log.error("Assistant clean-up failed", e);
        }
    }
}
