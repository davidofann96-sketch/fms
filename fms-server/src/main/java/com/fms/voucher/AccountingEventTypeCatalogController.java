package com.fms.voucher;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounting-event-types")
public class AccountingEventTypeCatalogController {
    private final AccountingEventTypeCatalog catalog;
    private final PermissionService permissions;
    private final TenantTableRouteService routes;

    public AccountingEventTypeCatalogController(AccountingEventTypeCatalog catalog,
        PermissionService permissions, TenantTableRouteService routes) {
        this.catalog = catalog;
        this.permissions = permissions;
        this.routes = routes;
    }

    @GetMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ApiResponse<AccountingEventTypeCatalog.CatalogView> list() {
        String tenantCode = permissions.currentPrincipal().tenantCode();
        try (var scope = routes.currentVoucherBusiness(tenantCode, VoucherBusinessAction.ACCOUNTING_EVENT_TYPE_VIEW)) {
            var result = catalog.listSelectable();
            scope.checkCurrentAction();
            var context = RequestContextHolder.get();
            return ApiResponse.success(result, context == null ? null : context.requestId());
        }
    }
}
