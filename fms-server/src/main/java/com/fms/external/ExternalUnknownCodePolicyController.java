package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/external/unknown-code-policies")
public class ExternalUnknownCodePolicyController {
    private final ExternalUnknownCodePolicyService service;
    public ExternalUnknownCodePolicyController(ExternalUnknownCodePolicyService service) { this.service = service; }
    @GetMapping public ApiResponse<List<ExternalUnknownCodePolicy>> list() { return ApiResponse.success(service.list(), requestId()); }
    @PutMapping public ApiResponse<List<ExternalUnknownCodePolicy>> save(@RequestBody List<ExternalUnknownCodePolicyCommand> commands) { return ApiResponse.success(service.save(commands), requestId()); }
    private String requestId() { return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId(); }
}
