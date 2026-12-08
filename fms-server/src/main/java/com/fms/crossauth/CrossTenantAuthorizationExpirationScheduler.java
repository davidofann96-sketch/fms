package com.fms.crossauth;

import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 上海时区每日检查，服务层按状态过滤，重复执行不会重复通知或审计。 */
@Component
class CrossTenantAuthorizationExpirationScheduler {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final CrossTenantAuthorizationService service;

    CrossTenantAuthorizationExpirationScheduler(CrossTenantAuthorizationService service) {
        this.service = service;
    }

    @Scheduled(cron = "0 5 0 * * *", zone = "Asia/Shanghai")
    void expireDueAuthorizations() {
        service.expireDueAuthorizations(CrossTenantAuthorizationService.ExpirationInvocation
            .scheduled(LocalDate.now(SHANGHAI)));
    }
}
