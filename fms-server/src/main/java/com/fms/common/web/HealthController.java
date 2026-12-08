package com.fms.common.web;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    @GetMapping("/api/v1/health")
    public ApiResponse<Map<String, String>> health() {
        String requestId = RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
        return ApiResponse.success(Map.of("status", "UP"), requestId);
    }
}
