package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/external/mapping-rules/versions")
public class ExternalRuleVersionController {
    private final ExternalRuleConfigurationService service;

    ExternalRuleVersionController(ExternalRuleConfigurationService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<ExternalRuleVersion>> list() {
        return ApiResponse.success(service.rules(), requestId());
    }

    @GetMapping("/{versionId}")
    public ApiResponse<ExternalRuleVersion> detail(@PathVariable long versionId) {
        return ApiResponse.success(service.detail(versionId), requestId());
    }

    @PostMapping
    public ApiResponse<ExternalRuleVersion> create(@RequestBody ExternalRuleDraftCommand command) {
        return ApiResponse.success(service.createDraft(command), requestId());
    }

    @PostMapping("/{versionId}/publish")
    public ApiResponse<ExternalRuleVersion> publish(@PathVariable long versionId) {
        return ApiResponse.success(service.publish(versionId), requestId());
    }

    @PutMapping("/{versionId}")
    public ApiResponse<ExternalRuleVersion> updateDraft(
        @PathVariable long versionId,
        @RequestBody ExternalRuleDraftCommand command
    ) {
        return ApiResponse.success(service.updateDraft(versionId, command), requestId());
    }

    @DeleteMapping("/{versionId}")
    public ApiResponse<Void> deleteDraft(@PathVariable long versionId) {
        service.deleteDraft(versionId);
        return ApiResponse.success(null, requestId());
    }

    @PostMapping("/{versionId}/retire")
    public ApiResponse<ExternalRuleVersion> retire(@PathVariable long versionId) {
        return ApiResponse.success(service.retire(versionId), requestId());
    }

    @PostMapping("/{versionId}/copy")
    public ApiResponse<ExternalRuleVersion> copy(@PathVariable long versionId) {
        return ApiResponse.success(service.copy(versionId), requestId());
    }

    @PostMapping("/{versionId}/simulate")
    public ApiResponse<ExternalRuleSimulationResult> simulate(
        @PathVariable long versionId,
        @RequestBody ExternalRuleSimulationCommand command
    ) {
        return ApiResponse.success(service.simulate(versionId, command), requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
