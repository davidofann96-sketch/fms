package com.fms.auth;

import java.sql.Connection;

/** 只核原企微会话来源事实；结果不授身份、企业或动作权限。 */
public interface WecomSessionSourceVerifier {
    enum Result { VALID, INVALID, UNKNOWN }

    Result verify(AuthService.WecomSessionSourceIntent intent, Connection connection,
        PrimaryTransactionContexts.CurrentTransaction original);
}
