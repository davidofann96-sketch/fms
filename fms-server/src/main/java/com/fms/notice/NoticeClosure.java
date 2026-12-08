package com.fms.notice;

import com.fms.tenant.TenantTableRouteService.NoticePublishSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.YearMonth;

/** 固定来源通知只投影最小摘要及本企受控入口。 */
enum NoticeClosure {
    TENANT_INITIALIZATION_COMPLETED(NoticePublishSource.TENANT_INITIALIZATION, "tenant-initialization-completed:",
        "企业初始化完成", "本企业的基础资料补初始化已完成。", "/enterprise-info"),
    CLOSING_REMINDER(NoticePublishSource.CLOSING_REMINDER, "closing-reminder:",
        "结账提醒", "会计期间尚未结账，请及时处理。", "/period"),
    DEPRECIATION_PENDING(NoticePublishSource.DEPRECIATION_PENDING, "depreciation-pending:",
        "折旧待计提提醒", "本期尚未生成折旧凭证草稿，请及时处理。", "/asset-depreciation"),
    VOUCHER_PENDING_REVIEW(NoticePublishSource.VOUCHER, "voucher:",
        "凭证待复核", "有一张凭证待复核。", "/vouchers?voucherId="),
    VOUCHER_REVIEW_RETURNED(NoticePublishSource.VOUCHER, "voucher:",
        "凭证复核退回", NoticeReliableMapper.VOUCHER_RETURN_SUMMARY, NoticeReliableMapper.VOUCHER_RETURN_TARGET_PREFIX),
    VOUCHER_POSTED(NoticePublishSource.VOUCHER, "voucher:",
        "凭证已记账", "您的凭证已记账。", "/vouchers?voucherId="),
    WECOM_BINDING_PENDING_REVIEW(NoticePublishSource.WECOM_BINDING_REVIEW, "wecom-binding-review:",
        "企业微信绑定待审核", "有一条企业微信绑定申请待审核。", "/users-roles?wecomReview="),
    CROSS_AUTHORIZATION_REVOKED(NoticePublishSource.CROSS_AUTHORIZATION, "cross-authorization:",
        "跨企业授权已撤销", "本企业收到的一项跨企业授权已撤销。", "/cross-authorizations"),
    CROSS_AUTHORIZATION_EXPIRED(NoticePublishSource.CROSS_AUTHORIZATION, "cross-authorization:",
        "跨企业授权已到期", "本企业收到的一项跨企业授权已到期。", "/cross-authorizations");

    final NoticePublishSource source;
    final String prefix, title, summary, target;

    NoticeClosure(NoticePublishSource source, String prefix, String title, String summary, String target) {
        this.source = source;
        this.prefix = prefix;
        this.title = title;
        this.summary = summary;
        this.target = target;
    }

    static NoticeClosure of(String type) {
        return switch (type) {
            case "TENANT_INITIALIZATION_COMPLETED" -> TENANT_INITIALIZATION_COMPLETED;
            case "CLOSING_REMINDER" -> CLOSING_REMINDER;
            case "DEPRECIATION_PENDING" -> DEPRECIATION_PENDING;
            case "VOUCHER_PENDING_REVIEW" -> VOUCHER_PENDING_REVIEW;
            case "VOUCHER_REVIEW_RETURNED" -> VOUCHER_REVIEW_RETURNED;
            case "VOUCHER_POSTED" -> VOUCHER_POSTED;
            case "WECOM_BINDING_PENDING_REVIEW" -> WECOM_BINDING_PENDING_REVIEW;
            case "CROSS_AUTHORIZATION_REVOKED" -> CROSS_AUTHORIZATION_REVOKED;
            case "CROSS_AUTHORIZATION_EXPIRED" -> CROSS_AUTHORIZATION_EXPIRED;
            case null, default -> null;
        };
    }

    String eventKey(String tenantCode, long id, String revision) {
        return prefix + switch (this) {
            case TENANT_INITIALIZATION_COMPLETED -> revision;
            case CLOSING_REMINDER -> {
                var period = reminderPeriod(id);
                yield period.getYear() + ":" + period.getMonthValue();
            }
            case DEPRECIATION_PENDING -> tenantCode + ":" + id;
            case VOUCHER_PENDING_REVIEW -> id + ":pending-review:" + revision;
            case VOUCHER_REVIEW_RETURNED -> id + ":review-returned:" + revision;
            case VOUCHER_POSTED -> id + ":posted:" + revision;
            case WECOM_BINDING_PENDING_REVIEW -> id + ":pending:" + revision;
            case CROSS_AUTHORIZATION_REVOKED -> id + ":revoked:" + revision;
            case CROSS_AUTHORIZATION_EXPIRED -> id + ":expired:" + revision;
        };
    }

    String target(long id) {
        if (monthlyReminder()) {
            var period = reminderPeriod(id);
            return target + "?year=" + period.getYear() + "&month=" + period.getMonthValue();
        }
        return this == WECOM_BINDING_PENDING_REVIEW || voucherSource() ? target + id : target;
    }

    boolean monthlyReminder() { return this == CLOSING_REMINDER || this == DEPRECIATION_PENDING; }
    boolean voucherSource() { return source == NoticePublishSource.VOUCHER; }
    boolean creatorResult() { return this == VOUCHER_REVIEW_RETURNED || this == VOUCHER_POSTED; }

    static YearMonth reminderPeriod(long objectRef) {
        int month = (int) (objectRef % 100);
        if (objectRef < 101 || objectRef > 999912 || month < 1 || month > 12) {
            throw new IllegalArgumentException("通知提醒期间无效");
        }
        return YearMonth.of((int) (objectRef / 100), month);
    }
    boolean systemInitiated() { return this != CROSS_AUTHORIZATION_REVOKED && this != TENANT_INITIALIZATION_COMPLETED && !voucherSource(); }

    byte[] payloadDigest(long userId, long id) {
        if (this == VOUCHER_REVIEW_RETURNED) return NoticeReliableMapper.voucherReturnDigest(userId, id);
        try {
            return MessageDigest.getInstance("SHA-256")
                .digest((name() + "\n" + userId + "\n" + summary + "\n" + target(id)).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("通知内容摘要算法不可用", unavailable);
        }
    }
}
