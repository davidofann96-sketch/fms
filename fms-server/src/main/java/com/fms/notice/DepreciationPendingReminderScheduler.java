package com.fms.notice;

import com.fms.asset.AssetDepreciationTaskService;
import com.fms.auth.AuthUserRepository;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.NoticePublishIntent;
import com.fms.tenant.TenantTableRouteService.NoticeTenantTarget;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.YearMonth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;

@Component
public class DepreciationPendingReminderScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(DepreciationPendingReminderScheduler.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final AssetDepreciationTaskService taskService;
    private final AuthUserRepository userRepository;
    private final NoticeService noticeService;
    private final TenantTableRouteService routes;

    DepreciationPendingReminderScheduler(
        AssetDepreciationTaskService taskService, AuthUserRepository userRepository, NoticeService noticeService
    ) {
        this(taskService, userRepository, noticeService, null);
    }

    @Autowired
    DepreciationPendingReminderScheduler(AssetDepreciationTaskService taskService, NoticeService noticeService,
        TenantTableRouteService routes) {
        this(taskService, null, noticeService, routes);
    }

    private DepreciationPendingReminderScheduler(AssetDepreciationTaskService taskService,
        AuthUserRepository userRepository, NoticeService noticeService, TenantTableRouteService routes) {
        this.taskService = taskService;
        this.userRepository = userRepository;
        this.noticeService = noticeService;
        this.routes = routes;
    }

    @Scheduled(cron = "0 0 9 1 * *", zone = "Asia/Shanghai")
    void remindMonthly() {
        remind(LocalDate.now(SHANGHAI));
    }

    void remind(LocalDate date) {
        if (date.getDayOfMonth() != 1) {
            return;
        }
        YearMonth period = YearMonth.from(date);
        if (routes != null) {
            for (NoticeTenantTarget target : routes.noticePublicationTenantTargets()) {
                try (TaskInvocation invocation = new TaskInvocation(target, period)) {
                    NoticePublishIntent intent = routes.issueDepreciationPendingNoticeIntent(invocation);
                    noticeService.publishToCurrentMembers(intent, invocation.eventKey(),
                        NoticeType.DEPRECIATION_PENDING, "折旧待计提提醒",
                        period + "存在可计提折旧的资产，尚未生成折旧凭证草稿，请及时处理。",
                        "/asset-depreciation?year=" + period.getYear() + "&month=" + period.getMonthValue());
                } catch (RuntimeException failure) {
                    LOG.warn("折旧待计提提醒失败，日期={}，企业编号={}，异常类型={}",
                        date, target.getTenantId(), failure.getClass().getSimpleName());
                }
            }
            return;
        }
        userRepository.findAll().stream()
            .filter(user -> user.enabled() && !user.deleted())
            .filter(user -> user.roleCodes().contains("finance_staff"))
            .flatMap(user -> user.tenantCodes().stream().map(tenantCode -> new Recipient(tenantCode, user.userId())))
            .filter(recipient -> hasReadyDepreciation(recipient.tenantCode(), period))
            .forEach(recipient -> noticeService.publish(
                recipient.tenantCode(), recipient.userId(),
                "depreciation-pending:" + recipient.tenantCode() + ":" + period.getYear() + String.format(java.util.Locale.ROOT, "%02d", period.getMonthValue()),
                NoticeType.DEPRECIATION_PENDING,
                "折旧待计提提醒",
                period + "存在可计提折旧的资产，尚未生成折旧凭证草稿，请及时处理。",
                "/asset-depreciation?year=" + period.getYear() + "&month=" + period.getMonthValue()
            ));
    }

    private boolean hasReadyDepreciation(String tenantCode, YearMonth period) {
        boolean completed = taskService.list(tenantCode).stream()
            .anyMatch(task -> task.year() == period.getYear() && task.month() == period.getMonthValue() && "草稿已生成".equals(task.status()));
        return !completed && taskService.readiness(tenantCode, period.getYear(), period.getMonthValue()).ready();
    }

    /** 本次折旧提醒固定到可信目录目标及原期间事件键。 */
    public static final class TaskInvocation implements AutoCloseable {
        private final NoticeTenantTarget target;
        private final YearMonth period;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;

        private TaskInvocation(NoticeTenantTarget target, YearMonth period) {
            if (target == null || period == null) throw new IllegalArgumentException("折旧提醒任务目标无效");
            this.target = target;
            this.period = period;
        }

        public String tenantCode() { requireCurrentInvocation(); return target.getTenantCode(); }
        public long tenantId() { requireCurrentInvocation(); return target.getTenantId(); }
        public NoticeTenantTarget target() { requireCurrentInvocation(); return target; }
        public YearMonth period() { requireCurrentInvocation(); return period; }
        public String eventKey() {
            requireCurrentInvocation();
            return "depreciation-pending:" + target.getTenantCode() + ":" + period.getYear()
                + String.format(java.util.Locale.ROOT, "%02d", period.getMonthValue());
        }
        public void requireCurrentInvocation() {
            if (Thread.currentThread() != owner || !active) throw new IllegalStateException("折旧提醒任务来源已失效");
        }
        @Override public void close() { requireCurrentInvocation(); active = false; }
    }

    private record Recipient(String tenantCode, long userId) { }
}
