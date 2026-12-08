package com.fms.auth;

/** 本次本人恢复输入只在请求内使用，不得记录或序列化。 */
@com.fasterxml.jackson.annotation.JsonIgnoreType
record AuthRecoveryCompleteRequest(String recoveryRequestId, String newPassword,
        String currentPassword, String verificationToken) {
    @Override public String toString() { return "AuthRecoveryCompleteRequest[验证输入已隐藏]"; }
}
