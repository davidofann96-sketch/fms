package com.fms.period;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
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
@RequestMapping("/api/v1/periods")
public class AccountingPeriodController {
    private final AccountingPeriodService service;
    private final PermissionService permissionService;
    private final AccountingPeriodCloseCoordinator closeCoordinator;

    public AccountingPeriodController(AccountingPeriodService service, PermissionService permissionService) {
        this(service,permissionService,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public AccountingPeriodController(AccountingPeriodService service, PermissionService permissionService,
            AccountingPeriodCloseCoordinator closeCoordinator) {
        this.service = service;
        this.permissionService = permissionService;
        this.closeCoordinator=closeCoordinator;
    }

    @GetMapping
    public ApiResponse<AccountingPeriodListResponse> list(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam(required = false) String status
    ) {
        permissionService.require("period:view");
        return ApiResponse.success(service.list(tenantCode, year, status), requestId());
    }

    @PostMapping
    public ApiResponse<AccountingPeriodResponse> create(@Valid @RequestBody AccountingPeriodCreateRequest request) {
        permissionService.require("period:manage");
        return ApiResponse.success(service.create(request), requestId());
    }

    @PutMapping("/{id}")
    public ApiResponse<AccountingPeriodResponse> update(
        @PathVariable String id,
        @Valid @RequestBody AccountingPeriodUpdateRequest request
    ) {
        permissionService.require("period:manage");
        return ApiResponse.success(service.update(id, request), requestId());
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
        @PathVariable String id,
        @RequestParam String tenantCode
    ) {
        permissionService.require("period:manage");
        service.delete(id, tenantCode);
        return ApiResponse.success(null, requestId());
    }

    @GetMapping("/report-range")
    public ApiResponse<ReportPeriodRangeResponse> reportRange(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam String periodType,
        @RequestParam(required = false) Integer month,
        @RequestParam(required = false) Integer quarter
    ) {
        permissionService.require("period:view");
        return ApiResponse.success(service.reportRange(tenantCode, year, periodType, month, quarter), requestId());
    }

    @GetMapping("/enabled-period")
    public ApiResponse<EnabledAccountingPeriodResponse> enabledPeriod(
        @RequestParam String tenantCode,
        @RequestParam int year
    ) {
        permissionService.require("period:view");
        return ApiResponse.success(service.enabledPeriod(tenantCode, year), requestId());
    }

    @PutMapping("/enabled-period")
    public ApiResponse<EnabledAccountingPeriodResponse> updateEnabledPeriod(
        @Valid @RequestBody EnabledAccountingPeriodRequest request
    ) {
        permissionService.require("period:manage");
        return ApiResponse.success(service.updateEnabledPeriod(request.tenantCode(), request.year(), request.month()), requestId());
    }

    @PostMapping("/{id}/simulate-carry-forward")
    public ApiResponse<CarryForwardResultResponse> simulateCarryForward(@PathVariable String id) {
        permissionService.require("period:carry");
        return ApiResponse.success(service.simulateCarryForward(id), requestId());
    }

    @PostMapping("/{id}/carry-forward")
    public ApiResponse<CarryForwardResultResponse> carryForward(@PathVariable String id) {
        permissionService.require("period:carry");
        return ApiResponse.success(service.carryForward(id), requestId());
    }

    @PostMapping("/{id}/cancel-carry-forward")
    public ApiResponse<AccountingPeriodResponse> cancelCarryForward(@PathVariable String id) {
        permissionService.require("period:carry");
        return ApiResponse.success(service.cancelCarryForward(id), requestId());
    }

    @PostMapping("/{id}/closing-check")
    public ApiResponse<ClosingCheckResponse> closingCheck(@PathVariable String id) {
        permissionService.require("period:view");
        return ApiResponse.success(service.closingCheck(id), requestId());
    }

    @PostMapping("/{id}/close")
    public ApiResponse<AccountingPeriodResponse> close(@PathVariable String id) {
        permissionService.require("period:close");
        return ApiResponse.success(closeCoordinator==null?service.close(id):closeCoordinator.close(id), requestId());
    }

    @PostMapping("/{id}/account-close")
    public ApiResponse<AccountingPeriodResponse> accountClose(@PathVariable String id) {
        permissionService.require("period:close");
        return ApiResponse.success(service.accountClose(id), requestId());
    }

    @PostMapping("/{id}/cancel-account-close")
    public ApiResponse<AccountingPeriodResponse> cancelAccountClose(@PathVariable String id) {
        permissionService.require("period:close");
        return ApiResponse.success(service.cancelAccountClose(id), requestId());
    }

    @PostMapping("/{id}/reverse-close")
    public ApiResponse<AccountingPeriodResponse> reverseClose(@PathVariable String id) {
        permissionService.require("period:close");
        permissionService.require("report:formal_void");
        return ApiResponse.success(closeCoordinator == null ? service.reverseClose(id) : closeCoordinator.reverseClose(id), requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
