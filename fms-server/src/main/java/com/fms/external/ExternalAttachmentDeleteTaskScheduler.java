package com.fms.external;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 生产实例提交后异步认领对象删除任务；调度失败不影响数据库销毁事务。 */
@Service
@ConditionalOnProperty(
    name = "fms.external.attachment.delete-task-enabled",
    havingValue = "true",
    matchIfMissing = false
)
class ExternalAttachmentDeleteTaskScheduler {
    private final ExternalAttachmentDeleteTaskService taskService;

    ExternalAttachmentDeleteTaskScheduler(ExternalAttachmentDeleteTaskService taskService) {
        this.taskService = taskService;
    }

    @Scheduled(
        fixedDelayString = "${fms.external.attachment.delete-task-delay-ms:60000}",
        initialDelayString = "${fms.external.attachment.delete-task-initial-delay-ms:60000}"
    )
    void run() {
        taskService.runOnce();
    }
}
