package com.fms.notice;

/** 本人通知范围；只允许可信企业工厂及平台身份工厂创建能力。 */
public sealed interface NoticeOwnAccess
    permits NoticeOwnWriteAccessService.Access, IdentityNoticeAccessService.Access {
    String getNoticeTable();
    String getNoticePreferenceTable();
    String getNoticeChannelPreferenceTable();
    String getLogicalTenantCode();
    long getNoticeUserId();
}
