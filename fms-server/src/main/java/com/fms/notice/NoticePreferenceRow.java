package com.fms.notice;

/** 已保存的通知偏好目标行；缺行不在此生成默认偏好。 */
public record NoticePreferenceRow(Long userId, String noticeType, Integer inAppEnabled,
    Integer wecomEnabled, String changedAtIso) {

    public NoticePreferenceRow {
        NoticeRowValues.positiveId(userId, "偏好用户ID");
        NoticeRowValues.type(noticeType);
        NoticeRowValues.flag(inAppEnabled, "站内渠道标志");
        NoticeRowValues.flag(wecomEnabled, "企微渠道标志");
        NoticeRowValues.time(changedAtIso, "偏好更新时间", false);
    }

    static NoticePreferenceRow from(NoticePreference preference) {
        NoticeRowValues.required(preference, "偏好来源");
        return new NoticePreferenceRow(preference.userId(), preference.type() == null ? null : preference.type().name(),
            preference.inAppEnabled() ? 1 : 0, preference.wecomEnabled() ? 1 : 0,
            NoticeRowValues.encodeTime(preference.updatedAt(), "偏好更新时间"));
    }

    /** 企业由调用方核实，缺行不能借转换器生成默认偏好。 */
    NoticePreference toPreference(String trustedTenantCode) {
        NoticeRowValues.required(trustedTenantCode, "可信企业编码");
        return new NoticePreference(trustedTenantCode, userId, NoticeType.valueOf(noticeType),
            inAppEnabled == 1, wecomEnabled == 1, NoticeRowValues.time(changedAtIso, "偏好更新时间", false));
    }
}
