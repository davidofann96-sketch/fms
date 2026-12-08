package com.fms.wecom;

import java.util.Objects;

/** 请求企业文本仅选择已登记候选，不用于直接路由，也不证明外部身份。 */
final class WecomAuthorizationUrls {
    private final WecomLoginAttempts attempts;
    private final WecomConfigurationRegistrations registrations;

    WecomAuthorizationUrls(WecomLoginAttempts attempts,WecomConfigurationRegistrations registrations) {
        this.attempts=Objects.requireNonNull(attempts);this.registrations=Objects.requireNonNull(registrations);
    }

    WecomAuthUrlResponse forTenant(String candidateTenantCode) {
        try {return attempts.issueAuthorizationUrl(registrations.entryForTenant(candidateTenantCode),registrations);}
        catch(RuntimeException failure) {throw new IllegalStateException("本次扫码尝试不可用，请重新发起");}
    }
}
