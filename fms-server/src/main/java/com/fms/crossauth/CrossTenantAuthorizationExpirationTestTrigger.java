package com.fms.crossauth;

import java.time.LocalDate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** test 环境显式日期触发器；默认空值不执行，不提供 HTTP 入口。 */
@Component
@Profile("test")
class CrossTenantAuthorizationExpirationTestTrigger {
    private final CrossTenantAuthorizationService service;
    private final String expirationDate;

    CrossTenantAuthorizationExpirationTestTrigger(
        CrossTenantAuthorizationService service,
        @Value("${fms.test.cross-authorization-expiration-date:}") String expirationDate
    ) {
        this.service = service;
        this.expirationDate = expirationDate;
    }

    @EventListener(ApplicationReadyEvent.class)
    void expireDueAuthorizations() {
        if (expirationDate == null || expirationDate.isBlank()) {
            return;
        }
        service.expireDueAuthorizations(CrossTenantAuthorizationService.ExpirationInvocation
            .test(LocalDate.parse(expirationDate)));
    }
}
