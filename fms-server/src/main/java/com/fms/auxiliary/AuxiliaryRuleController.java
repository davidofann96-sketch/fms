package com.fms.auxiliary;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import com.fms.tenant.AuditHistoryArchiveReader;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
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
@RequestMapping("/api/v1/aux-rules")
public class AuxiliaryRuleController {
    private final AuxiliaryService service;
    private final PermissionService permissionService;
    private AuditHistoryArchiveReader archives;

    public AuxiliaryRuleController(AuxiliaryService service, PermissionService permissionService) {
        this.service = service;
        this.permissionService = permissionService;
    }

    @Autowired
    void setSubjectCopyArchives(AuditHistoryArchiveReader archives) {
        this.archives = archives;
    }

    @GetMapping("/templates")
    public ApiResponse<List<ObjectNode>> templates(@RequestParam(name = "tenantCode", required = false) String tenantCode) {
        permissionService.require("auxiliary_rule_template:view");
        return ApiResponse.success(service.currentRuleTemplates(tenantCode), requestId());
    }

    @GetMapping
    public ApiResponse<List<AuxiliaryRuleResponse>> rules(
        @RequestParam("tenantCode") String tenantCode,
        @RequestParam(name = "year", required = false) String year,
        @RequestParam(name = "versionCode", required = false) String versionCode,
        @RequestParam(name = "subjectScope", required = false) String subjectScope,
        @RequestParam(name = "dimCode", required = false) String dimCode,
        @RequestParam(name = "required", required = false) String required,
        @RequestParam(name = "business", required = false) String business,
        @RequestParam(name = "status", required = false) String status,
        @RequestParam(name = "keyword", required = false) String keyword
    ) {
        var query = new AuxiliaryRuleListQuery(year, versionCode, subjectScope, dimCode, required, business, status, keyword);
        if (AuxiliaryRuleListQuery.DEFAULT.equals(query)) return rules(tenantCode);
        permissionService.require("auxiliary_rule:view");
        return ApiResponse.success(service.rules(tenantCode, query), requestId());
    }

    public ApiResponse<List<AuxiliaryRuleResponse>> rules(String tenantCode) {
        permissionService.require("auxiliary_rule:view");
        return ApiResponse.success(service.rules(tenantCode), requestId());
    }

    @PostMapping
    public ApiResponse<AuxiliaryRuleOperationReceipt.Outcome> create(@RequestBody String body) {
        permissionService.require("auxiliary_rule:create");
        return ApiResponse.success(service.createRule(body), requestId());
    }

    @PutMapping("/{id}")
    public ApiResponse<AuxiliaryRuleOperationReceipt.Outcome> edit(@PathVariable("id") long id, @RequestBody String body) {
        permissionService.require("auxiliary_rule:edit");
        return ApiResponse.success(service.editRule(id, body), requestId());
    }

    @PostMapping("/copy")
    public ApiResponse<AuxiliaryRuleOperationReceipt.Outcome> copy(@RequestBody String body) {
        permissionService.require("auxiliary_rule:copy");
        return ApiResponse.success(service.copyRules(body), requestId());
    }

    @PostMapping("/apply-template")
    public ApiResponse<?> applyTemplate(@RequestBody String body) {
        permissionService.require("auxiliary_rule_template:apply");
        var request = AuxiliaryRuleTemplateApplication.parse(body);
        return archives.read(() -> request.mode() == AuxiliaryRuleTemplateApplication.Mode.PREVIEW
            ? ApiResponse.success(service.previewRuleTemplates(request), requestId())
            : ApiResponse.success(service.applyRuleTemplates(request), requestId()));
    }

    @GetMapping("/{id}/impact")
    public ApiResponse<AuxiliaryRuleImpactResponse> impact(
        @PathVariable long id,
        @RequestParam String tenantCode
    ) {
        permissionService.require("auxiliary_rule:validate");
        return ApiResponse.success(service.validateRuleImpact(tenantCode, id), requestId());
    }

    @GetMapping("/{id}")
    public ApiResponse<AuxiliaryRuleResponse> ruleDetail(@PathVariable("id") long id,
        @RequestParam("tenantCode") String tenantCode) {
        permissionService.require("auxiliary_rule:view");
        return ApiResponse.success(service.ruleDetail(tenantCode, id), requestId());
    }

    @PutMapping("/{id}/status")
    public ApiResponse<AuxiliaryRuleOperationReceipt.Outcome> updateStatus(@PathVariable("id") long id, @RequestBody String body) {
        permissionService.require("auxiliary_rule:status");
        return ApiResponse.success(service.changeRuleStatus(id, body), requestId());
    }

    @PutMapping("/batch-status")
    public ApiResponse<AuxiliaryRuleOperationReceipt.Outcome> updateBatchStatus(@RequestBody String body) {
        permissionService.require("auxiliary_rule:status");
        return ApiResponse.success(service.changeRuleStatuses(body), requestId());
    }

    @DeleteMapping("/{id}")
    public ApiResponse<AuxiliaryRuleOperationReceipt.Outcome> delete(@PathVariable("id") long id,
        @RequestParam("tenantCode") String tenantCode, @RequestBody String body) {
        permissionService.require("auxiliary_rule:delete");
        var outcome = service.deleteCompleteRule(tenantCode, id, body);
        return ApiResponse.success("COMMITTED".equals(outcome.status()) ? null : outcome, requestId());
    }

    ApiResponse<Void> delete(long id, String tenantCode) {
        permissionService.require("auxiliary_rule:delete");
        service.deleteRule(tenantCode, id);
        return ApiResponse.success(null, requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
