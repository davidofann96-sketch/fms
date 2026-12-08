package com.fms.period;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import java.util.List;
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
@RequestMapping("/api/v1/carry-forward-rules")
public class CarryForwardRuleController {
    private final AccountingPeriodService service;
    private final PermissionService permissionService;

    public CarryForwardRuleController(AccountingPeriodService service, PermissionService permissionService) {
        this.service = service;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<List<CarryForwardRuleResponse>> list(@RequestParam String tenantCode) {
        permissionService.require("period:rule");
        return ApiResponse.success(service.rules(tenantCode), requestId());
    }

    @PostMapping
    public ApiResponse<CarryForwardRuleResponse> create(@Valid @RequestBody CarryForwardRuleCreateRequest request) {
        permissionService.require("period:rule");
        return ApiResponse.success(service.createRule(request), requestId());
    }

    @PutMapping("/{ruleCode}")
    public ApiResponse<CarryForwardRuleResponse> update(
        @PathVariable String ruleCode,
        @Valid @RequestBody CarryForwardRuleUpdateRequest request
    ) {
        permissionService.require("period:rule");
        return ApiResponse.success(service.updateRule(request.tenantCode(), ruleCode, request), requestId());
    }

    @PutMapping("/{ruleCode}/status")
    public ApiResponse<CarryForwardRuleResponse> updateStatus(
        @PathVariable String ruleCode,
        @Valid @RequestBody CarryForwardRuleStatusRequest request
    ) {
        permissionService.require("period:rule");
        return ApiResponse.success(service.updateRuleStatus(request.tenantCode(), ruleCode, request.enabled()), requestId());
    }

    @DeleteMapping("/{ruleCode}")
    public ApiResponse<Void> delete(@PathVariable String ruleCode, @RequestParam String tenantCode) {
        permissionService.require("period:rule");
        service.deleteRule(tenantCode, ruleCode);
        return ApiResponse.success(null, requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
