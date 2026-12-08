package com.fms.asset;

import java.time.YearMonth;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AssetDepreciationScheduler {
    private final AssetDepreciationTaskService taskService;

    public AssetDepreciationScheduler(AssetDepreciationTaskService taskService) {
        this.taskService = taskService;
    }

    @Scheduled(cron = "0 10 2 1 * *", zone = "Asia/Shanghai")
    public void executePreviousMonth() {
        try (Invocation invocation = new Invocation(YearMonth.now().minusMonths(1))) {
            invocation.requireActive();
            taskService.executeScheduled(invocation);
        }
    }

    public static final class Invocation implements AutoCloseable {
        private final YearMonth period;
        private final Thread issuer;
        private boolean active = true;

        private Invocation(YearMonth period) {
            if (period == null) throw new IllegalArgumentException("定时折旧期间无效");
            this.period = period;
            this.issuer = Thread.currentThread();
        }

        public void requireActive() {
            if (issuer != Thread.currentThread() || !active) {
                throw new IllegalStateException("定时折旧调用凭据无效");
            }
        }

        public YearMonth period() {
            requireActive();
            return period;
        }

        @Override
        public void close() {
            requireActive();
            active = false;
        }
    }
}
