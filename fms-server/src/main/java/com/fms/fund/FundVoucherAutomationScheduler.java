package com.fms.fund;

import java.time.YearMonth;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class FundVoucherAutomationScheduler {
    private final FundVoucherAutomationService service;
    public FundVoucherAutomationScheduler(FundVoucherAutomationService service) { this.service = service; }

    @Scheduled(cron = "0 30 2 1 * *", zone = "Asia/Shanghai")
    public void executePreviousMonth() {
        try (Invocation invocation = new Invocation(YearMonth.now().minusMonths(1))) {
            invocation.requireActive();
            service.executeScheduled(invocation);
        }
    }

    public static final class Invocation implements AutoCloseable {
        private final YearMonth period;
        private final Thread issuer;
        private boolean active = true;

        private Invocation(YearMonth period) {
            if (period == null) throw new IllegalArgumentException("定时制证期间无效");
            this.period = period;
            this.issuer = Thread.currentThread();
        }

        public void requireActive() {
            if (issuer != Thread.currentThread() || !active) {
                throw new IllegalStateException("定时制证调用凭据无效");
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
