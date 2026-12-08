package com.fms.user;

/** 发起结果不含临时密码；编号仅供本人后续查询。 */
public record PasswordRecoveryRequestResponse(String recoveryRequestId, String userId, String state) { }
