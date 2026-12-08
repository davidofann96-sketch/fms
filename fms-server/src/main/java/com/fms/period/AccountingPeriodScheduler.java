package com.fms.period;

import com.fms.audit.TenantSystemTaskAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.ScheduledTenantTarget;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class AccountingPeriodScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(AccountingPeriodScheduler.class);
    private static final String BUSINESS_ZONE = "Asia/Shanghai";

    private final TenantTableRouteService routes;
    private final AccountingPeriodService periods;
    private final TenantSystemTaskAuditWriter audits;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public AccountingPeriodScheduler(TenantTableRouteService routes, AccountingPeriodService periods,
        TenantSystemTaskAuditWriter audits, PlatformTransactionManager manager) {
        this.routes = routes;
        this.periods = periods;
        this.audits = audits;
        this.read = transaction(manager, true);
        this.write = transaction(manager, false);
    }

    private static TransactionTemplate transaction(PlatformTransactionManager manager, boolean readOnly) {
        var transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setReadOnly(readOnly);
        return transaction;
    }

    @Scheduled(cron = "0 0 0 1 * *", zone = BUSINESS_ZONE)
    public void backfillCurrentMonth() {
        try (var invocation = new Invocation(YearMonth.now(ZoneId.of(BUSINESS_ZONE)))) {
            List<ScheduledTenantTarget> targets;
            try {
                targets = read.execute(status -> routes.scheduledTargets(invocation));
                if (targets == null) throw new IllegalStateException("定时补期目标读取无结果");
            } catch (RuntimeException failure) {
                LOGGER.error("会计期间补期目标读取失败 actor=SYSTEM_TASK trigger=MONTHLY_SCHEDULE month={} reason={}",
                    invocation.period(), failureReason(failure));
                return;
            }
            for (var target : targets) {
                String tenant = target.tenantCode(invocation);
                try {
                    Boolean created = write.execute(status -> {
                        try (var scope = routes.currentScheduledTask(invocation, target)) {
                            var creation = periods.createScheduledPeriod(scope);
                            if (creation == null) return false;
                            audits.appendPeriodBackfill(scope, creation);
                            return true;
                        }
                    });
                    LOGGER.info("会计期间自动补齐 actor=SYSTEM_TASK trigger=MONTHLY_SCHEDULE tenant={} month={} created={}",
                        tenant, invocation.period(), created);
                } catch (RuntimeException failure) {
                    LOGGER.error("会计期间自动补齐失败 actor=SYSTEM_TASK trigger=MONTHLY_SCHEDULE tenant={} month={} reason={}",
                        tenant, invocation.period(), failureReason(failure));
                }
            }
        }
    }

    private static String failureReason(RuntimeException failure) {
        return failure instanceof BusinessException business
            ? Integer.toString(business.code()) : failure.getClass().getSimpleName();
    }

    public static final class Invocation implements AutoCloseable {
        private final YearMonth month;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;

        private Invocation(YearMonth month) {
            this.month = month;
        }

        public YearMonth period() {
            if (!active || Thread.currentThread() != owner) throw new IllegalStateException("定时补期调用已失效");
            return month;
        }

        @Override
        public void close() {
            period();
            active = false;
        }
    }
}
