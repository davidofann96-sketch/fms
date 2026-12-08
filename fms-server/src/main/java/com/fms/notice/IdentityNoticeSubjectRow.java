package com.fms.notice;

/** 平台身份资料的最小投影；用户名按原UTF-8字节比较，不读取口令或联系方式。 */
public record IdentityNoticeSubjectRow(Long userId, byte[] usernameBytes, Integer enabled, Integer deleted) {
    public IdentityNoticeSubjectRow {
        usernameBytes = usernameBytes == null ? null : usernameBytes.clone();
    }

    @Override
    public byte[] usernameBytes() {
        return usernameBytes == null ? null : usernameBytes.clone();
    }
}
