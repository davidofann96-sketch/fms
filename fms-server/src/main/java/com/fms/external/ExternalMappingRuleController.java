package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/external/mapping-rules")
public class ExternalMappingRuleController {
    private final ExternalMappingRuleService service;

    public ExternalMappingRuleController(ExternalMappingRuleService service) {
        this.service = service;
    }

    @PostMapping
    public ApiResponse<ExternalMappingRule> create(@RequestBody ExternalMappingRuleCommand command) {
        return ApiResponse.success(service.create(command), requestId());
    }

    @GetMapping
    public ApiResponse<List<ExternalMappingRule>> list() {
        return ApiResponse.success(service.list(), requestId());
    }

    @PutMapping("/{ruleId}")
    public ApiResponse<ExternalMappingRule> update(@PathVariable long ruleId, @RequestBody ExternalMappingRuleCommand command) {
        return ApiResponse.success(service.update(ruleId, command), requestId());
    }

    @PutMapping("/{ruleId}/enabled")
    public ApiResponse<ExternalMappingRule> setEnabled(@PathVariable long ruleId, @RequestBody ExternalMappingRuleEnabledRequest request) {
        return ApiResponse.success(service.setEnabled(ruleId, request.enabled()), requestId());
    }

    @DeleteMapping("/{ruleId}")
    public ApiResponse<Void> delete(@PathVariable long ruleId) {
        service.delete(ruleId);
        return ApiResponse.success(null, requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
