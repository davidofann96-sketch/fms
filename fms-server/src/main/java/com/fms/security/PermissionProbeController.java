package com.fms.security;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PermissionProbeController {
    private final PermissionService permissionService;

    public PermissionProbeController(PermissionService permissionService) {
        this.permissionService = permissionService;
    }

    @GetMapping("/api/v1/protected-probe")
    public ApiResponse<Map<String, String>> protectedProbe() {
        permissionService.require("system:probe");
        String requestId = RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
        return ApiResponse.success(Map.of("status", "OK"), requestId);
    }
}
