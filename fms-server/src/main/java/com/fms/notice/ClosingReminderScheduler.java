package com.fms.notice;

import com.fms.auth.AuthUserRepository;
import com.fms.period.AccountingPeriodRepository;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.NoticePublishIntent;
import com.fms.tenant.TenantTableRouteService.NoticeTenantTarget;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

/** 月末最后三天按当前企业期间及成员资格发布结账提醒。 */
@Component
public class ClosingReminderScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(ClosingReminderScheduler.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final AccountingPeriodRepository periodRepository;
    private final AuthUserRepository userRepository;
    private final NoticeService noticeService;
    private final TenantTableRouteService routes;

    ClosingReminderScheduler(
        AccountingPeriodRepository periodRepository, AuthUserRepository userRepository, NoticeService noticeService
    ) {
        this(periodRepository, userRepository, noticeService, null);
    }

    @Autowired
    ClosingReminderScheduler(AccountingPeriodRepository periodRepository, NoticeService noticeService,
        TenantTableRouteService routes) {
        this(periodRepository, null, noticeService, routes);
    }

    private ClosingReminderScheduler(AccountingPeriodRepository periodRepository, AuthUserRepository userRepository,
        NoticeService noticeService, TenantTableRouteService routes) {
        this.periodRepository = periodRepository;
        this.userRepository = userRepository;
        this.noticeService = noticeService;
        this.routes = routes;
    }

    @Scheduled(cron = "0 0 9 26-31 * *", zone = "Asia/Shanghai")
    public void remindDaily() {
        remind(LocalDate.now(SHANGHAI));
    }

    void remind(LocalDate date) {
        if (!isInLastThreeDays(date)) {
            return;
        }
        YearMonth period = YearMonth.from(date);
        String targetPath = "/period?year=" + period.getYear() + "&month=" + period.getMonthValue();
        if (routes != null) {
            for (NoticeTenantTarget target : routes.noticePublicationTenantTargets()) {
                try (TaskInvocation invocation = new TaskInvocation(target, period)) {
                    if (noticeService.isClosingReminderPeriodClosed(invocation)) continue;
                    NoticePublishIntent intent = routes.issueClosingReminderNoticeIntent(invocation);
                    noticeService.publishToCurrentMembers(intent, invocation.eventKey(),
                        NoticeType.CLOSING_REMINDER, "结账提醒", period + "尚未结账，请及时处理", targetPath);
                } catch (RuntimeException failure) {
                    LOG.warn("结账提醒失败，日期={}，企业编号={}，异常类型={}",
                        date, target.getTenantId(), failure.getClass().getSimpleName());
                }
            }
            return;
        }
        userRepository.findAll().stream()
            .filter(user -> user.enabled() && !user.deleted())
            .filter(user -> user.roleCodes().contains("finance_manager") || user.roleCodes().contains("finance_staff"))
            .flatMap(user -> user.tenantCodes().stream().map(tenantCode -> new Recipient(tenantCode, user.userId())))
            .filter(recipient -> !periodRepository.isAccountClosed(
                recipient.tenantCode(), period.getYear(), period.getMonthValue()))
            .forEach(recipient -> noticeService.publish(
                recipient.tenantCode(), recipient.userId(),
                "closing-reminder:" + period.getYear() + ":" + period.getMonthValue(),
                NoticeType.CLOSING_REMINDER, "结账提醒", period + "尚未结账，请及时处理", targetPath
            ));
    }

    static boolean isInLastThreeDays(LocalDate date) {
        return date.plusDays(3).getMonth() != date.getMonth();
    }

    /** 本次月末提醒固定到可信目录目标及原期间事件键。 */
    public static final class TaskInvocation implements AutoCloseable {
        private final NoticeTenantTarget target;
        private final YearMonth period;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;

        private TaskInvocation(NoticeTenantTarget target, YearMonth period) {
            if (target == null || period == null) throw new IllegalArgumentException("结账提醒任务目标无效");
            this.target = target;
            this.period = period;
        }

        public String tenantCode() { requireCurrentInvocation(); return target.getTenantCode(); }
        public long tenantId() { requireCurrentInvocation(); return target.getTenantId(); }
        public int year() { requireCurrentInvocation(); return period.getYear(); }
        public int month() { requireCurrentInvocation(); return period.getMonthValue(); }
        public String eventKey() {
            requireCurrentInvocation();
            return "closing-reminder:" + period.getYear() + ":" + period.getMonthValue();
        }
        public void requireCurrentInvocation() {
            if (Thread.currentThread() != owner || !active) throw new IllegalStateException("结账提醒任务来源已失效");
        }
        @Override public void close() { requireCurrentInvocation(); active = false; }
    }

    private record Recipient(String tenantCode, long userId) { }
}
