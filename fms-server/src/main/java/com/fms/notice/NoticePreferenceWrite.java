package com.fms.notice;

/** 明确保存的通知偏好；不接受企业或接收人身份。 */
public record NoticePreferenceWrite(
    String noticeType, Integer inAppEnabled, Integer wecomEnabled, String changedAtIso
) {
    public NoticePreferenceWrite {
        NoticeRowValues.type(noticeType);
        NoticeRowValues.flag(inAppEnabled, "站内通知开关");
        NoticeRowValues.flag(wecomEnabled, "企微通知开关");
        NoticeRowValues.time(changedAtIso, "通知偏好变更时间", false);
    }
}
