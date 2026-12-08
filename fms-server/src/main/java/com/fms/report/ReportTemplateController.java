package com.fms.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import java.io.IOException;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/report-templates")
public class ReportTemplateController {
    private final ReportTemplateService service;
    private final PermissionService permissionService;

    public ReportTemplateController(ReportTemplateService service, PermissionService permissionService) {
        this.service = service;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<List<ReportTemplateResponse>> list(
        @RequestParam String tenantCode,
        @RequestParam(required = false) String reportType,
        @RequestParam(required = false) String source,
        @RequestParam(required = false) String status
    ) {
        requireTemplatePermission(tenantCode, "report:template_view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.list(tenantCode, reportType, source, status), requestId());
    }

    @GetMapping("/system/initial-definitions")
    public ApiResponse<List<SystemReportInitialDefinition.Option>> listSystemInitialDefinitions() {
        requireTemplatePermission("system", "report:template_publish");
        ensureCurrentTenant("system");
        return ApiResponse.success(service.listSystemInitialDefinitions(), requestId());
    }

    @GetMapping("/generation-rules")
    public ApiResponse<List<ReportGenerationRuleResponse>> generationRules(
        @RequestParam String tenantCode
    ) {
        permissionService.require("report:rule_view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.generationRules(tenantCode), requestId());
    }

    @PutMapping("/{templateCode}/generation-rules/{periodType}/status")
    public ApiResponse<ReportGenerationRuleResponse> updateGenerationRuleStatus(
        @PathVariable String templateCode,
        @PathVariable String periodType,
        @RequestParam String tenantCode,
        @RequestParam boolean enabled
    ) {
        permissionService.require("report:rule_status");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.updateGenerationRuleStatus(tenantCode, templateCode, periodType, enabled), requestId());
    }

    @PutMapping("/{templateCode}/generation-rule/status")
    public ApiResponse<ReportGenerationRuleResponse> updateMultiPeriodGenerationRuleStatus(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestParam boolean enabled
    ) {
        permissionService.require("report:rule_status");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.updateGenerationRuleStatus(tenantCode, templateCode, enabled), requestId());
    }

    @PutMapping("/{templateCode}/generation-rules/{periodType}")
    public ApiResponse<ReportGenerationRuleResponse> saveGenerationRule(
        @PathVariable String templateCode,
        @PathVariable String periodType,
        @RequestParam String tenantCode,
        @RequestBody ReportGenerationRuleSaveRequest request
    ) {
        permissionService.require("report:rule_edit");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.saveGenerationRule(tenantCode, templateCode, periodType, request), requestId());
    }

    @PutMapping("/{templateCode}/generation-rule")
    public ApiResponse<ReportGenerationRuleResponse> saveMultiPeriodGenerationRule(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestBody ReportGenerationRuleSaveRequest request
    ) {
        permissionService.require("report:rule_edit");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.saveGenerationRule(tenantCode, templateCode, request), requestId());
    }

    @GetMapping("/{templateCode}")
    public ApiResponse<ReportTemplateDetailResponse> detail(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        requireTemplatePermission(tenantCode, "report:template_view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.detail(tenantCode, templateCode), requestId());
    }

    @PostMapping("/{templateCode}/output-audit")
    public ApiResponse<String> recordOutputOperation(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestParam String operation
    ) {
        requireTemplatePermission(tenantCode,
            "print".equalsIgnoreCase(operation) ? "report:template_print" : "report:template_export");
        ensureCurrentTenant(tenantCode);
        service.recordOutputOperation(tenantCode, templateCode, operation);
        return ApiResponse.success("已记录", requestId());
    }

    public ApiResponse<ReportTemplateResponse> copySystemPreset(
        String templateCode, String tenantCode
    ) {
        return copySystemPreset(templateCode, tenantCode, null);
    }

    @PostMapping("/{templateCode}/copy")
    public ApiResponse<ReportTemplateResponse> copySystemPreset(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestParam(required = false) String expectedSourceVersion
    ) {
        if ("system".equals(tenantCode)) {
            requireTemplatePermission(tenantCode, "report:template_copy");
            ensureCurrentTenant(tenantCode);
            return ApiResponse.success(service.copySystemPresetDraft(templateCode), requestId());
        }
        permissionService.require("report:template_create");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.copySystemPreset(tenantCode, templateCode, expectedSourceVersion), requestId());
    }

    public ApiResponse<ReportTemplateResponse> createFromSystemPreset(
        String templateCode, String tenantCode, ReportTemplateDraftRequest request
    ) {
        return createFromSystemPreset(templateCode, tenantCode, request, null);
    }

    @PostMapping("/{templateCode}/create")
    public ApiResponse<ReportTemplateResponse> createFromSystemPreset(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestBody(required = false) ReportTemplateDraftRequest request,
        @RequestParam(required = false) String expectedSourceVersion
    ) {
        permissionService.require("report:template_create");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.createFromSystemPreset(tenantCode, templateCode, request, expectedSourceVersion), requestId());
    }

    @DeleteMapping("/{templateCode}")
    public ApiResponse<Void> deleteEnterpriseTemplate(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        permissionService.require("report:template_delete");
        ensureCurrentTenant(tenantCode);
        service.deleteEnterpriseTemplate(tenantCode, templateCode);
        return ApiResponse.success(null, requestId());
    }

    @PostMapping("/{templateCode}/duplicate")
    public ApiResponse<ReportTemplateResponse> duplicateEnterpriseTemplate(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        permissionService.require("report:template_copy");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.copyEnterpriseTemplate(tenantCode, templateCode), requestId());
    }

    @PostMapping("/import")
    public ApiResponse<ReportTemplateDetailResponse> importTemplate(
        @RequestParam String tenantCode,
        @RequestBody ReportTemplateImportRequest request
    ) {
        permissionService.require("report:template_import");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.importEnterpriseTemplate(tenantCode, request), requestId());
    }

    @PostMapping(value = "/import/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<ReportTemplateDetailResponse> importTemplateFile(
        @RequestParam String tenantCode,
        @RequestParam String templateName,
        @RequestParam String accountingStandard,
        @RequestParam String reportType,
        @RequestParam MultipartFile file
    ) throws IOException {
        permissionService.require("report:template_import");
        ensureCurrentTenant(tenantCode);
        if (file.isEmpty() || file.getOriginalFilename() == null || !file.getOriginalFilename().toLowerCase().endsWith(".xlsx")) {
            throw new BusinessException(2728, "请上传 .xlsx 格式的报表模板文件", HttpStatus.BAD_REQUEST);
        }
        return ApiResponse.success(
            service.importEnterpriseTemplateXlsx(tenantCode, templateName, accountingStandard, reportType, file.getBytes()),
            requestId()
        );
    }

    @GetMapping("/{templateCode}/columns")
    public ApiResponse<ReportTemplateColumnSettingResponse> columnSettings(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        requireTemplatePermission(tenantCode, "report:template_view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.columnSettings(tenantCode, templateCode), requestId());
    }

    @PutMapping("/{templateCode}/columns")
    public ApiResponse<ReportTemplateColumnSettingResponse> saveColumnSettings(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestBody ReportTemplateColumnSettingRequest request
    ) {
        requireTemplatePermission(tenantCode, "report:template_edit");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.saveColumnSettings(tenantCode, templateCode, request), requestId());
    }

    @PostMapping("/{templateCode}/enable")
    public ApiResponse<ReportTemplateResponse> enable(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        permissionService.require("report:template_enable");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.enable(tenantCode, templateCode), requestId());
    }

    @PostMapping("/{templateCode}/disable")
    public ApiResponse<ReportTemplateResponse> disable(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        permissionService.require("report:template_disable");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.disable(tenantCode, templateCode), requestId());
    }

    @PutMapping("/{templateCode}/draft")
    public ApiResponse<ReportTemplateDetailResponse> saveDraft(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestBody ReportTemplateDraftRequest request
    ) {
        requireTemplatePermission(tenantCode, "report:template_edit");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.saveDraft(tenantCode, templateCode, request), requestId());
    }

    public ApiResponse<ReportTemplateDetailResponse> publish(String templateCode, String tenantCode) {
        return publish(templateCode, tenantCode, null);
    }

    @PostMapping("/{templateCode}/publish")
    public ApiResponse<ReportTemplateDetailResponse> publish(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestBody(required = false) JsonNode initial
    ) {
        if ("system".equals(tenantCode)) {
            requireTemplatePermission(tenantCode, "report:template_publish");
            ensureCurrentTenant(tenantCode);
            if (initial == null) return ApiResponse.success(service.publishSystemPreset(templateCode), requestId());
            var digest = initial.get("initialDefinitionSha256");
            if (!initial.isObject() || initial.size() != 1 || digest == null || !digest.isTextual()) {
                throw new BusinessException(4002, "首次发布仅接收系统定义摘要", HttpStatus.BAD_REQUEST);
            }
            return ApiResponse.success(service.publishInitialSystemPreset(templateCode, digest.textValue()), requestId());
        }
        permissionService.require("report:template_manage");
        ensureCurrentTenant(tenantCode);
        throw new BusinessException(2707, "企业租户不能发布报表模板", HttpStatus.FORBIDDEN);
    }

    @GetMapping("/{templateCode}/preview")
    public ApiResponse<ReportTemplatePreviewResponse> preview(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestParam(required = false) String versionCode
    ) {
        requireTemplatePermission(tenantCode, "report:template_view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.preview(tenantCode, templateCode, versionCode), requestId());
    }

    @GetMapping("/{templateCode}/versions")
    public ApiResponse<List<ReportTemplateVersionResponse>> versions(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        requireTemplatePermission(tenantCode, "report:template_version_view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.versions(tenantCode, templateCode), requestId());
    }

    private void requireTemplatePermission(String tenantCode, String permission) {
        permissionService.require(permission);
        if ("system".equals(tenantCode)) {
            permissionService.require("report:template_system_manage");
        }
    }

    private void ensureCurrentTenant(String tenantCode) {
        if (!permissionService.currentPrincipal().tenantCode().equals(tenantCode)) {
            throw new BusinessException(2703, "\u4e0d\u80fd\u8bbf\u95ee\u5176\u4ed6\u4f01\u4e1a\u7684\u62a5\u8868\u6a21\u677f", HttpStatus.FORBIDDEN);
        }
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
