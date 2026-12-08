package com.fms.notice;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 密码有效期 180 天；到期前 7 天提醒本人修改。 */
@Component
public class PasswordExpirationReminderScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(PasswordExpirationReminderScheduler.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final int PASSWORD_VALIDITY_DAYS = 180;
    static final int REMINDER_LEAD_DAYS = 7;
    private final NoticeService noticeService;

    PasswordExpirationReminderScheduler(NoticeService noticeService) {
        this.noticeService = noticeService;
    }

    @Scheduled(cron = "0 5 9 * * *", zone = "Asia/Shanghai")
    void remindDaily() {
        remind(LocalDateTime.now(SHANGHAI));
    }

    void remind(LocalDateTime now) {
        LocalDate runDate = now.toLocalDate();
        int failed = 0;
        for (var subject : noticeService.passwordExpirationSubjects()) {
            if (!valid(subject)) continue;
            LocalDate expiresOn;
            try {
                expiresOn = expiryDate(subject.passwordChangedAt());
            } catch (DateTimeException invalid) {
                continue;
            }
            if (!expiresOn.minusDays(REMINDER_LEAD_DAYS).equals(runDate)) continue;
            TaskInvocation invocation = new TaskInvocation(subject, runDate);
            invocation.begin();
            try {
                noticeService.publishPasswordExpiration(invocation);
            } catch (RuntimeException failure) {
                // 各身份独立提交。此人的资格或写入失败不影响当天其余提醒。
                failed++;
            } finally {
                invocation.finish();
            }
        }
        if (failed > 0) LOG.warn("密码到期提醒日期={}，处理失败的身份数={}", runDate, failed);
    }

    private boolean valid(NoticeRecipientMapper.PasswordExpirationSubject subject) {
        return subject != null && Integer.valueOf(1).equals(subject.verified())
            && subject.userId() != null && subject.userId() > 0
            && subject.passwordChangedAt() != null && !subject.passwordChangedAt().isBlank();
    }

    /** 按原定时任务的北京时间取到期日；历史无偏移值只沿用原本地日期。 */
    static LocalDate expiryDate(String passwordChangedAt) {
        OffsetDateTime changedAt;
        try {
            changedAt = OffsetDateTime.parse(passwordChangedAt);
        } catch (DateTimeParseException noOffset) {
            return LocalDateTime.parse(passwordChangedAt).plusDays(PASSWORD_VALIDITY_DAYS).toLocalDate();
        }
        return changedAt.plusDays(PASSWORD_VALIDITY_DAYS).atZoneSameInstant(SHANGHAI).toLocalDate();
    }

    static String eventKey(long userId, LocalDate expiresOn) {
        return "password-expiring:" + userId + ":" + expiresOn;
    }

    /** 本次定时触发签发的私有快照；持久化层会锁同一公共身份行并逐字段重核。 */
    public static final class TaskInvocation {
        private final long identityId;
        private final String defaultTenantCode;
        private final String passwordChangedAt;
        private final Long profileUserId;
        private final Integer profileEnabled;
        private final Integer profileDeleted;
        private final LocalDate runDate;
        private final Thread owner = Thread.currentThread();
        private boolean active;
        private boolean finished;

        private TaskInvocation(NoticeRecipientMapper.PasswordExpirationSubject subject, LocalDate runDate) {
            this.identityId = subject.userId();
            this.defaultTenantCode = subject.defaultTenantCode();
            this.passwordChangedAt = subject.passwordChangedAt();
            this.profileUserId = subject.profileUserId();
            this.profileEnabled = subject.profileEnabled();
            this.profileDeleted = subject.profileDeleted();
            this.runDate = runDate;
        }

        private void begin() {
            if (Thread.currentThread() != owner || active || finished) throw invalid();
            active = true;
        }

        private void finish() {
            requireCurrentInvocation();
            active = false;
            finished = true;
        }

        public void requireCurrentInvocation() {
            if (Thread.currentThread() != owner || !active || finished) throw invalid();
        }

        public long identityId() { requireCurrentInvocation(); return identityId; }
        public LocalDate runDate() { requireCurrentInvocation(); return runDate; }
        public String defaultTenantCode() { requireCurrentInvocation(); return defaultTenantCode; }
        public boolean platformNoticeCandidate() {
            requireCurrentInvocation();
            return (defaultTenantCode == null || defaultTenantCode.isBlank() || "system".equalsIgnoreCase(defaultTenantCode))
                && Long.valueOf(identityId).equals(profileUserId)
                && Integer.valueOf(1).equals(profileEnabled) && Integer.valueOf(0).equals(profileDeleted);
        }
        public boolean matches(NoticeRecipientMapper.PasswordExpirationSubject subject) {
            requireCurrentInvocation();
            return subject != null && identityId == subject.userId()
                && java.util.Objects.equals(defaultTenantCode, subject.defaultTenantCode())
                && java.util.Objects.equals(passwordChangedAt, subject.passwordChangedAt())
                && java.util.Objects.equals(profileUserId, subject.profileUserId())
                && java.util.Objects.equals(profileEnabled, subject.profileEnabled())
                && java.util.Objects.equals(profileDeleted, subject.profileDeleted())
                && Integer.valueOf(1).equals(subject.verified());
        }

        private static IllegalStateException invalid() {
            return new IllegalStateException("密码提醒任务来源已失效");
        }
    }
}
