package com.fms.wecom;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.employee.EmployeeService;
import com.fms.security.PermissionService;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wecom")
public class WecomController {
    private final EmployeeService employees;
    private final PermissionService permissions;
    private final WecomSynchronizationGate gate;
    private final ObjectProvider<WecomSynchronization> synchronizations;

    public WecomController(EmployeeService employees, PermissionService permissions,
            WecomSynchronizationGate gate, ObjectProvider<WecomSynchronization> synchronizations) {
        this.employees = employees; this.permissions = permissions;
        this.gate = gate; this.synchronizations = synchronizations;
    }

    @PostMapping("/sync-departments")
    public ApiResponse<WecomSyncResult> syncDepartments() {
        gate.requireEnabled(homeTenantCode());
        var synchronization = synchronizations.getIfAvailable();
        if (synchronization == null) throw WecomSynchronizationGate.unavailable();
        return ApiResponse.success(synchronization.synchronize(), requestId());
    }

    @GetMapping("/employees")
    public ApiResponse<List<WecomEmployeeResponse>> employees() {
        return ApiResponse.success(employees.findByTenant(homeTenantCode()).stream().map(employee -> new WecomEmployeeResponse(
            employee.wxUserId(), employee.realName().isEmpty() ? null : employee.realName(), employee.phone(), employee.email(), employee.userId(),
            employee.enabled(), employee.departmentName())).toList(), requestId());
    }

    private String homeTenantCode() {
        var principal = permissions.currentPrincipal();
        if (principal.isCrossTenant() || "system".equalsIgnoreCase(principal.homeTenantCode())
                || !principal.homeTenantCode().equals(principal.tenantCode())) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        return principal.homeTenantCode();
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
