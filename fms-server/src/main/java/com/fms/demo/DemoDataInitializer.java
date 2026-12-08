package com.fms.demo;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.AccountingStandard;
import com.fms.tenant.CarryForwardMethod;
import com.fms.tenant.InitializationMode;
import com.fms.tenant.TenantCreateRequest;
import com.fms.tenant.TenantService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

@Component
class DemoDataInitializer implements CommandLineRunner {
    private final boolean enabled;
    private final TenantService tenantService;

    DemoDataInitializer(
        @Value("${fms.demo.enabled:false}") boolean enabled,
        TenantService tenantService
    ) {
        this.enabled = enabled;
        this.tenantService = tenantService;
    }

    @Override
    public void run(String... args) {
        if (!enabled) {
            return;
        }
        // 新企业的未配置企微行由建企事务初始化，演示启动不补改既有企业配置。
        try {
            tenantService.create(new TenantCreateRequest(
                "demo",
                "演示企业",
                "演示",
                AccountingStandard.small,
                CarryForwardMethod.balance_sheet,
                InitializationMode.auto,
                null,
                50,
                "本地联调用演示企业"
            ));
        } catch (BusinessException exception) {
            if (exception.code() != 1001) {
                throw exception;
            }
        }
    }
}
