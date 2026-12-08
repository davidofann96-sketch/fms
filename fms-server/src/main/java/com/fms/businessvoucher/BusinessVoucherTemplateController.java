package com.fms.businessvoucher;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.BusinessAuditAppendScope;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.voucher.VoucherEntryTemplateSnapshotReader;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/voucher-templates")
public class BusinessVoucherTemplateController {
    private final BusinessVoucherTemplateService service;
    private final PermissionService permissionService;
    private final TenantTableRouteService routes;
    private final VoucherEntryTemplateSnapshotReader entrySnapshots;

    public BusinessVoucherTemplateController(
        BusinessVoucherTemplateService service,
        PermissionService permissionService,
        TenantTableRouteService routes,
        VoucherEntryTemplateSnapshotReader entrySnapshots
    ) {
        this.service = service;
        this.permissionService = permissionService;
        this.routes = routes;
        this.entrySnapshots = entrySnapshots;
    }

    @GetMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ApiResponse<List<BusinessVoucherTemplate>> list(@RequestParam String tenantCode) {
        permissionService.require("voucher_template:view");
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = routes.currentVoucherBusiness(
                 tenantCode, VoucherBusinessAction.BUSINESS_TEMPLATE_VIEW)) {
            return ApiResponse.success(service.list(scope), requestId());
        }
    }

    @PostMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ApiResponse<BusinessVoucherTemplate> create(@Valid @RequestBody VoucherTemplateCommand command) {
        permissionService.require("voucher_template:manage");
        ensureCurrentTenant(command.tenantCode());
        BusinessWriteRoute route = routes.currentExclusiveWrite();
        try (VoucherBusinessScope scope = routes.currentVoucherBusiness(
                 route, VoucherBusinessAction.BUSINESS_TEMPLATE_CREATE)) {
            BusinessAuditAppendScope auditScope = routes.currentHomeBusinessAuditAppend(route);
            return ApiResponse.success(service.create(scope, command, auditScope), requestId());
        }
    }

    @PutMapping("/{templateId}")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ApiResponse<BusinessVoucherTemplate> update(
        @PathVariable long templateId,
        @Valid @RequestBody VoucherTemplateCommand command
    ) {
        permissionService.require("voucher_template:manage");
        ensureCurrentTenant(command.tenantCode());
        BusinessWriteRoute route = routes.currentExclusiveWrite();
        try (VoucherBusinessScope scope = routes.currentVoucherBusiness(
                 route, VoucherBusinessAction.BUSINESS_TEMPLATE_EDIT)) {
            BusinessAuditAppendScope auditScope = routes.currentHomeBusinessAuditAppend(route);
            return ApiResponse.success(service.update(scope, templateId, command, auditScope), requestId());
        }
    }

    @PostMapping("/{templateId}/archive")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ApiResponse<BusinessVoucherTemplate> archive(
        @PathVariable long templateId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("voucher_template:manage");
        ensureCurrentTenant(tenantCode);
        BusinessWriteRoute route = routes.currentExclusiveWrite();
        try (VoucherBusinessScope scope = routes.currentVoucherBusiness(
                 route, VoucherBusinessAction.BUSINESS_TEMPLATE_EDIT)) {
            BusinessAuditAppendScope auditScope = routes.currentHomeBusinessAuditAppend(route);
            return ApiResponse.success(service.archive(scope, templateId, auditScope), requestId());
        }
    }

    @GetMapping("/{templateId}/changes")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ApiResponse<List<VoucherTemplateChangeLog>> changes(
        @PathVariable long templateId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("voucher_template:view");
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = routes.currentVoucherBusiness(
                 tenantCode, VoucherBusinessAction.BUSINESS_TEMPLATE_VIEW)) {
            return ApiResponse.success(service.changes(scope, templateId), requestId());
        }
    }

    @GetMapping("/snapshots/{voucherId}")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ApiResponse<?> snapshot(@PathVariable long voucherId) {
        permissionService.require("voucher_template:view");
        String tenantCode = permissionService.currentPrincipal().tenantCode();
        try (VoucherBusinessScope scope = routes.currentVoucherBusiness(
                 tenantCode, VoucherBusinessAction.BUSINESS_TEMPLATE_VIEW)) {
            String source = entrySnapshots.sourceKind(scope, voucherId);
            if ("MAPPING".equals(source)) {
                VoucherGenerationSnapshot snapshot = service.snapshot(scope, voucherId);
                ensureCurrentTenant(snapshot.tenantCode());
                return ApiResponse.success(snapshot, requestId());
            }
            if (!"ENTRY".equals(source)) {
                throw new BusinessException(4403, "未找到凭证生成快照", HttpStatus.NOT_FOUND);
            }
        }
        return ApiResponse.success(entrySnapshots.read(tenantCode, voucherId), requestId());
    }

    @GetMapping("/{templateId}/snapshots")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ApiResponse<List<VoucherGenerationSnapshot>> snapshots(
        @PathVariable long templateId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("voucher_template:view");
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = routes.currentVoucherBusiness(
                 tenantCode, VoucherBusinessAction.BUSINESS_TEMPLATE_VIEW)) {
            return ApiResponse.success(service.snapshots(scope, templateId), requestId());
        }
    }

    private void ensureCurrentTenant(String tenantCode) {
        if (!permissionService.currentPrincipal().tenantCode().equals(tenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的凭证模板", HttpStatus.FORBIDDEN);
        }
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? null : RequestContextHolder.get().requestId();
    }
}
