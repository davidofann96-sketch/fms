package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/external/v1")
public class ExternalHealthController {
    @GetMapping("/health")
    public ApiResponse<String> health() {
        return ApiResponse.success("ok", RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId());
    }
}
