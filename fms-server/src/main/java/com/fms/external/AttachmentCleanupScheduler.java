package com.fms.external;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 生产附件清理入口；任务本身不依赖 JVM 锁。 */
@Service
class AttachmentCleanupScheduler {
    private final AttachmentCleanupService cleanupService;

    AttachmentCleanupScheduler(AttachmentCleanupService cleanupService) {
        this.cleanupService = cleanupService;
    }

    @Scheduled(
        fixedDelayString = "${fms.external.attachment.cleanup-delay-ms:60000}",
        initialDelayString = "${fms.external.attachment.cleanup-initial-delay-ms:60000}"
    )
    void cleanExpiredAttachments() {
        cleanupService.runOnce();
    }
}
