package com.fms.auxiliary;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/aux-dim-types")
public class AuxiliaryTypeController {
    private final AuxiliaryService service;
    private final PermissionService permissionService;

    public AuxiliaryTypeController(AuxiliaryService service, PermissionService permissionService) {
        this.service = service;
        this.permissionService = permissionService;
    }

    @PostMapping("/initialize")
    public ApiResponse<List<AuxiliaryTypeResponse>> initialize(@Valid @RequestBody AuxiliaryInitializeRequest request) {
        permissionService.require("tenant:initialize_manual");
        return ApiResponse.success(service.initializeTenant(request.tenantCode()), requestId());
    }

    @GetMapping
    public ApiResponse<List<AuxiliaryTypeResponse>> list(@RequestParam String tenantCode) {
        permissionService.require("auxiliary:view");
        return ApiResponse.success(service.listTypes(tenantCode), requestId());
    }

    @PutMapping("/{dimCode}")
    public ApiResponse<AuxiliaryTypeResponse> update(
        @PathVariable String dimCode,
        @Valid @RequestBody AuxiliaryTypeUpdateRequest request
    ) {
        if (request.displayName() != null && !request.displayName().isBlank()) {
            permissionService.require("auxiliary:custom_name_edit");
        }
        if (request.enabled() != null) permissionService.require("auxiliary:status");
        if (request.groupEnabled() != null) permissionService.require("auxiliary:group_setting");
        return ApiResponse.success(
            service.updateType(request.tenantCode(), dimCode, request.displayName(), request.enabled(),
                request.groupEnabled(), request.expectedState()),
            requestId()
        );
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
