package com.fms.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/asset-categories")
public class AssetCategoryController {
    private final AssetCategoryService service;
    private final PermissionService permissionService;
    private AssetCategoryBatchStatusService batchStatus;

    public AssetCategoryController(AssetCategoryService service, PermissionService permissionService) {
        this.service = service;
        this.permissionService = permissionService;
    }

    @Autowired
    public void setBatchStatus(AssetCategoryBatchStatusService batchStatus) {
        this.batchStatus = batchStatus;
    }

    @GetMapping
    public ApiResponse<List<AssetCategory>> list(@RequestParam String tenantCode) {
        permissionService.require("asset_category:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.list(tenantCode), requestId());
    }

    @GetMapping("/{categoryCode}")
    public ApiResponse<AssetCategory> detail(
        @PathVariable String categoryCode,
        @RequestParam String tenantCode
    ) {
        permissionService.require("asset_category:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.detail(tenantCode, categoryCode), requestId());
    }

    @PostMapping("/initialize")
    public ApiResponse<List<AssetCategory>> initialize(
        @RequestParam String tenantCode,
        @RequestParam int year
    ) {
        permissionService.require("asset_category:manage");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.initializeTenant(tenantCode, year), requestId());
    }

    @PostMapping
    public ApiResponse<AssetCategory> create(@Valid @RequestBody AssetCategoryCommand command) {
        permissionService.require("asset_category:manage");
        ensureCurrentTenant(command.tenantCode());
        return ApiResponse.success(service.create(command), requestId());
    }

    @PutMapping("/{categoryCode}")
    public ApiResponse<AssetCategory> update(
        @PathVariable String categoryCode,
        @RequestParam(required = false) String expectedImpact,
        @Valid @RequestBody AssetCategoryCommand command
    ) {
        permissionService.require("asset_category:manage");
        ensureCurrentTenant(command.tenantCode());
        return ApiResponse.success(service.update(command.tenantCode(), categoryCode, command, expectedImpact), requestId());
    }

    @GetMapping("/{categoryCode}/impact")
    public ApiResponse<AssetCategoryService.CategoryImpact> impact(
        @PathVariable String categoryCode, @RequestParam String tenantCode
    ) {
        permissionService.require("asset_category:manage");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.impact(tenantCode, categoryCode), requestId());
    }

    @PostMapping("/batch-status/precheck")
    public ApiResponse<AssetCategoryService.BatchStatusPrecheck> precheckBatchStatus(
        @Valid @RequestBody AssetCategoryBatchPrecheckRequest request
    ) {
        permissionService.require("asset_category:manage");
        ensureCurrentHomeTenant(request.tenantCode());
        return ApiResponse.success(service.precheckBatchStatus(request), requestId());
    }

    @PutMapping("/batch-status")
    public ApiResponse<AssetCategoryStatusReceipts.Outcome> submitBatchStatus(@RequestBody JsonNode body) {
        permissionService.require("asset_category:manage");
        return ApiResponse.success(batchStatus.submit(body), requestId());
    }

    @GetMapping("/batch-status/operations/{operationId}")
    public ApiResponse<AssetCategoryStatusReceipts.Outcome> readBatchStatus(
        @PathVariable String operationId, @RequestParam String tenantCode
    ) {
        permissionService.require("asset_category:manage");
        ensureCurrentHomeTenant(tenantCode);
        return ApiResponse.success(batchStatus.result(tenantCode, operationId), requestId());
    }

    @PutMapping("/{categoryCode}/status")
    public ApiResponse<AssetCategory> changeStatus(
        @PathVariable String categoryCode,
        @RequestParam String tenantCode,
        @RequestParam boolean enabled,
        @RequestParam(required = false) String expectedImpact
    ) {
        permissionService.require("asset_category:manage");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.changeStatus(tenantCode, categoryCode, enabled, expectedImpact), requestId());
    }

    @DeleteMapping("/{categoryCode}")
    public ApiResponse<Void> delete(
        @PathVariable String categoryCode,
        @RequestParam String tenantCode,
        @RequestParam(required = false) String expectedImpact
    ) {
        permissionService.require("asset_category:manage");
        ensureCurrentTenant(tenantCode);
        service.delete(tenantCode, categoryCode, expectedImpact);
        return ApiResponse.success(null, requestId());
    }

    private void ensureCurrentTenant(String tenantCode) {
        if (!permissionService.currentPrincipal().tenantCode().equals(tenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的资产分类", HttpStatus.FORBIDDEN);
        }
    }

    private void ensureCurrentHomeTenant(String tenantCode) {
        ensureCurrentTenant(tenantCode);
        var principal = permissionService.currentPrincipal();
        if (principal.isCrossTenant() || !tenantCode.equals(principal.homeTenantCode())) {
            throw new BusinessException(4404, "不能访问其他企业的资产分类", HttpStatus.FORBIDDEN);
        }
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? null : RequestContextHolder.get().requestId();
    }
}
