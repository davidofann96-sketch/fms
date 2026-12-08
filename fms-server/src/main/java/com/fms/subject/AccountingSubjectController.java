package com.fms.subject;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/subjects")
public class AccountingSubjectController {
    private final AccountingSubjectService service;
    private final PermissionService permissionService;

    public AccountingSubjectController(AccountingSubjectService service, PermissionService permissionService) {
        this.service = service;
        this.permissionService = permissionService;
    }

    @PostMapping("/initialize")
    public ApiResponse<AccountingSubjectTreeResponse> initialize(
        @Valid @RequestBody AccountingSubjectInitializeRequest request
    ) {
        permissionService.require("subject:create");
        return ApiResponse.success(
            service.initializeTenant(request.tenantCode(), request.year(), request.presetVersionCode()),
            requestId()
        );
    }

    @GetMapping
    public ApiResponse<AccountingSubjectTreeResponse> tree(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam(required = false) String versionCode
    ) {
        permissionService.require("subject:view");
        return ApiResponse.success(service.tree(tenantCode, year, versionCode), requestId());
    }

    @PostMapping("/{tenantCode}/{year}")
    public ApiResponse<AccountingSubjectResponse> createRoot(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @RequestParam(required = false) String versionCode,
        @Valid @RequestBody AccountingSubjectCreateRootRequest request
    ) {
        permissionService.require("subject:create");
        return ApiResponse.success(
            service.createRoot(tenantCode, year, versionCode, request.subjectName(), request.category(), request.direction(),
                request.remark(), !Boolean.FALSE.equals(request.enabled())),
            requestId()
        );
    }

    @PostMapping("/{tenantCode}/{year}/{parentCode}/children")
    public ApiResponse<AccountingSubjectResponse> createChild(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String parentCode,
        @RequestParam(required = false) String versionCode,
        @Valid @RequestBody AccountingSubjectCreateChildRequest request
    ) {
        permissionService.require("subject:create");
        return ApiResponse.success(service.createChild(tenantCode, year, versionCode, parentCode, request.subjectName(),
            request.remark(), !Boolean.FALSE.equals(request.enabled())), requestId());
    }

    @PutMapping("/{tenantCode}/{year}/{subjectCode}")
    public ApiResponse<AccountingSubjectResponse> update(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String subjectCode,
        @RequestParam(required = false) String versionCode,
        @Valid @RequestBody AccountingSubjectUpdateRequest request
    ) {
        permissionService.require("subject:edit");
        return ApiResponse.success(
            service.update(tenantCode, year, versionCode, subjectCode, request.subjectName(), request.remark(),
                request.changeReason(), request.expectedContentRevision(), request.expectedSubjectId()),
            requestId()
        );
    }

    @GetMapping("/{tenantCode}/{year}/versions")
    public ApiResponse<java.util.List<AccountingSubjectVersionResponse>> versions(
        @PathVariable String tenantCode,
        @PathVariable int year
    ) {
        permissionService.requireCurrentHomeAction("subject:version_view", tenantCode);
        return ApiResponse.success(service.versions(tenantCode, year), requestId());
    }

    @GetMapping(value = "/{tenantCode}/{year}/versions", params = "copySourceVersionCode")
    public ApiResponse<java.util.List<AccountingSubjectVersionResponse>> copySource(
        @PathVariable String tenantCode, @PathVariable int year, @RequestParam String copySourceVersionCode
    ) {
        permissionService.requireCurrentHomeAction("subject:version_view", tenantCode);
        return ApiResponse.success(java.util.List.of(service.copySource(tenantCode, year, copySourceVersionCode)), requestId());
    }

    @GetMapping("/system-presets/{year}/versions")
    public ApiResponse<java.util.List<AccountingSubjectVersionResponse>> systemPresetVersions(
        @PathVariable int year
    ) {
        permissionService.require("subject:version_view");
        return ApiResponse.success(service.systemPresetVersions(year), requestId());
    }

    @GetMapping(value = "/system-presets/{year}/versions", params = "copySourceVersionCode")
    public ApiResponse<java.util.List<AccountingSubjectVersionResponse>> systemPresetCopySource(
        @PathVariable int year, @RequestParam String copySourceVersionCode
    ) {
        permissionService.require("subject:version_view");
        return ApiResponse.success(java.util.List.of(service.systemPresetCopySource(year, copySourceVersionCode)), requestId());
    }

    @GetMapping("/system-presets/{year}/versions/{versionCode}")
    public ApiResponse<AccountingSubjectTreeResponse> systemPresetTree(
        @PathVariable int year,
        @PathVariable String versionCode
    ) {
        permissionService.require("subject:version_view");
        return ApiResponse.success(service.systemPresetTree(year, versionCode), requestId());
    }

    @PostMapping("/system-presets/{year}/versions/{sourceVersionCode}/copy")
    public ApiResponse<AccountingSubjectVersionResponse> copySystemPresetDraftVersion(
        @PathVariable int year,
        @PathVariable String sourceVersionCode,
        @Valid @RequestBody AccountingSubjectVersionCreateRequest request
    ) {
        permissionService.require("subject:system_template_manage");
        return ApiResponse.success(service.copySystemPresetDraftVersion(year, sourceVersionCode, request.versionCode(),
            request.requireSourceRevision()), requestId());
    }

    @PostMapping("/system-presets/{year}/versions/{versionCode}/subjects")
    public ApiResponse<AccountingSubjectVersionResponse> createSystemPresetSubject(@PathVariable int year,
        @PathVariable String versionCode, @RequestBody AccountingSubjectService.SystemPresetDraftChange request) {
        permissionService.require("subject:system_template_manage");
        return ApiResponse.success(service.changeSystemPresetDraft(year, versionCode, null,
            AccountingSubjectService.SystemPresetDraftOperation.CREATE, request), requestId());
    }

    @PutMapping("/system-presets/{year}/versions/{versionCode}/subjects/{subjectCode}")
    public ApiResponse<AccountingSubjectVersionResponse> editSystemPresetSubject(@PathVariable int year,
        @PathVariable String versionCode, @PathVariable String subjectCode,
        @RequestBody AccountingSubjectService.SystemPresetDraftChange request) {
        permissionService.require("subject:system_template_manage");
        return ApiResponse.success(service.changeSystemPresetDraft(year, versionCode, subjectCode,
            AccountingSubjectService.SystemPresetDraftOperation.EDIT, request), requestId());
    }

    @PutMapping("/system-presets/{year}/versions/{versionCode}/subjects/{subjectCode}/disable")
    public ApiResponse<AccountingSubjectVersionResponse> disableSystemPresetSubject(@PathVariable int year,
        @PathVariable String versionCode, @PathVariable String subjectCode,
        @RequestBody AccountingSubjectService.SystemPresetDraftChange request) {
        permissionService.require("subject:system_template_manage");
        return ApiResponse.success(service.changeSystemPresetDraft(year, versionCode, subjectCode,
            AccountingSubjectService.SystemPresetDraftOperation.DISABLE, request), requestId());
    }

    public ApiResponse<AccountingSubjectVersionResponse> publishSystemPresetVersion(int year, String versionCode) {
        return publishSystemPresetVersion(year, versionCode, null);
    }

    @GetMapping("/system-presets/{year}/fixed-definitions")
    public ApiResponse<java.util.List<AccountingSubjectService.FixedSystemPresetOption>> listFixedSystemPresetDefinitions(
        @PathVariable int year
    ) {
        permissionService.require("subject:system_template_manage");
        return ApiResponse.success(service.listFixedSystemPresetDefinitions(year), requestId());
    }

    @PutMapping("/system-presets/{year}/versions/{versionCode}/publish")
    public ApiResponse<AccountingSubjectVersionResponse> publishSystemPresetVersion(
        @PathVariable int year, @PathVariable String versionCode, @RequestBody(required = false) JsonNode initial
    ) {
        permissionService.require("subject:system_template_manage");
        if (initial == null) return ApiResponse.success(service.publishSystemPresetVersion(year, versionCode), requestId());
        var digest = initial.get("initialDefinitionSha256");
        if (!initial.isObject() || initial.size() != 1 || digest == null || !digest.isTextual()) {
            throw new com.fms.common.exception.BusinessException(2024, "固定科目树发布仅接收定义摘要",
                org.springframework.http.HttpStatus.BAD_REQUEST);
        }
        return ApiResponse.success(service.publishFixedSystemPresetVersion(year, versionCode, digest.textValue()), requestId());
    }

    @PutMapping("/system-presets/{year}/versions/{versionCode}/cancel-publish")
    public ApiResponse<AccountingSubjectVersionResponse> cancelPublishSystemPresetVersion(
        @PathVariable int year,
        @PathVariable String versionCode
    ) {
        permissionService.require("subject:system_template_manage");
        return ApiResponse.success(service.cancelPublishSystemPresetVersion(year, versionCode), requestId());
    }

    @PostMapping("/{tenantCode}/{year}/versions")
    public ApiResponse<AccountingSubjectVersionResponse> createVersion(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @Valid @RequestBody AccountingSubjectVersionCreateRequest request
    ) {
        permissionService.require("subject:version_manage");
        return ApiResponse.success(service.createVersion(tenantCode, year, request.versionCode(), request.autoReuse()), requestId());
    }

    @PostMapping("/{tenantCode}/{year}/versions/{sourceVersionCode}/copy")
    public ApiResponse<AccountingSubjectVersionResponse> copyVersion(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String sourceVersionCode,
        @Valid @RequestBody AccountingSubjectVersionCreateRequest request
    ) {
        permissionService.require("subject:version_manage");
        return ApiResponse.success(
            service.copyVersion(tenantCode, year, sourceVersionCode, request.versionCode(), request.autoReuse(),
                request.requireSourceRevision()),
            requestId()
        );
    }

    @PostMapping("/{tenantCode}/{year}/versions/from-system-preset/{presetVersionCode}")
    public ApiResponse<AccountingSubjectVersionResponse> copySystemPresetVersion(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String presetVersionCode,
        @Valid @RequestBody AccountingSubjectVersionCreateRequest request
    ) {
        permissionService.require("subject:version_manage");
        return ApiResponse.success(
            service.copySystemPresetVersion(tenantCode, year, presetVersionCode, request.versionCode(), request.autoReuse(),
                request.requireSourceRevision()),
            requestId()
        );
    }

    @GetMapping("/{tenantCode}/{year}/versions/{versionCode}/preset-supplement")
    public ApiResponse<SubjectPresetSupplement.Preview> previewPresetSupplement(@PathVariable String tenantCode,
        @PathVariable int year, @PathVariable String versionCode, @RequestParam String presetVersionCode) {
        permissionService.requireCurrentHomeAction("subject:version_manage", tenantCode);
        return ApiResponse.success(service.previewPresetSupplement(tenantCode, year, versionCode, presetVersionCode), requestId());
    }

    @PostMapping("/{tenantCode}/{year}/versions/{versionCode}/preset-supplement")
    public ApiResponse<SubjectPresetSupplement.Result> applyPresetSupplement(@PathVariable String tenantCode,
        @PathVariable int year, @PathVariable String versionCode, @RequestBody SubjectPresetSupplement.Command command) {
        permissionService.requireCurrentHomeAction("subject:version_manage", tenantCode);
        return ApiResponse.success(service.applyPresetSupplement(tenantCode, year, versionCode, command), requestId());
    }

    @PutMapping("/{tenantCode}/{year}/versions/{versionCode}/enable")
    public ApiResponse<AccountingSubjectVersionResponse> enableVersion(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String versionCode
    ) {
        permissionService.require("subject:version_manage");
        return ApiResponse.success(service.enableVersion(tenantCode, year, versionCode), requestId());
    }

    @GetMapping("/{tenantCode}/{year}/versions/{versionCode}/enable-precheck")
    public ApiResponse<AccountingSubjectEnablePrecheckResponse> enablePrecheck(@PathVariable String tenantCode,
        @PathVariable int year, @PathVariable String versionCode) {
        permissionService.requireCurrentHomeAction("subject:version_manage", tenantCode);
        return ApiResponse.success(service.enablePrecheck(tenantCode, year, versionCode), requestId());
    }

    @PutMapping("/{tenantCode}/versions/{versionCode}/archive")
    public ApiResponse<AccountingSubjectArchiveResponse> archiveVersion(@PathVariable String tenantCode,
        @PathVariable String versionCode) {
        permissionService.requireCurrentHomeAction("subject:version_archive", tenantCode);
        return ApiResponse.success(service.archiveVersion(tenantCode, versionCode), requestId());
    }

    @PutMapping("/{tenantCode}/{year}/versions/{versionCode}/disable")
    public ApiResponse<AccountingSubjectVersionResponse> disableVersion(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String versionCode
    ) {
        permissionService.require("subject:version_manage");
        return ApiResponse.success(service.disableVersion(tenantCode, year, versionCode), requestId());
    }

    @PutMapping("/{tenantCode}/{year}/versions/{versionCode}")
    public ApiResponse<AccountingSubjectVersionResponse> updateVersion(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String versionCode,
        @Valid @RequestBody AccountingSubjectVersionUpdateRequest request
    ) {
        permissionService.require("subject:version_manage");
        return ApiResponse.success(
            service.updateVersion(tenantCode, year, versionCode, request.effectiveYears(), request.autoReuse()),
            requestId()
        );
    }

    @DeleteMapping("/{tenantCode}/{year}/versions/{versionCode}")
    public ApiResponse<Void> deleteVersion(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String versionCode
    ) {
        permissionService.require("subject:version_manage");
        service.deleteVersion(tenantCode, year, versionCode);
        return ApiResponse.success(null, requestId());
    }

    @GetMapping("/{tenantCode}/{year}/changes")
    public ApiResponse<java.util.List<AccountingSubjectChangeRecordResponse>> changes(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @RequestParam(required = false) String subjectCode
    ) {
        permissionService.require("subject:version_view");
        return ApiResponse.success(service.changes(tenantCode, year, subjectCode), requestId());
    }

    @GetMapping("/{tenantCode}/{year}/{subjectCode}/references")
    public ApiResponse<AccountingSubjectReferenceResponse> references(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String subjectCode,
        @RequestParam(required = false) String versionCode
    ) {
        permissionService.require("subject:reference");
        return ApiResponse.success(service.references(tenantCode, year, versionCode, subjectCode), requestId());
    }

    @PutMapping("/batch-status")
    public ApiResponse<java.util.List<AccountingSubjectResponse>> batchStatus(
        @Valid @RequestBody AccountingSubjectBatchStatusRequest request
    ) {
        permissionService.require("subject:status");
        return ApiResponse.success(
            service.batchStatus(
                request.tenantCode(),
                request.year(),
                request.versionCode(),
                request.subjectCodes(),
                request.enabled(),
                request.confirmedImpact(),
                request.changeReason()
            ),
            requestId()
        );
    }

    @PostMapping("/export")
    public ApiResponse<AccountingSubjectExportResponse> export(
        @Valid @RequestBody AccountingSubjectExportRequest request
    ) {
        permissionService.require("subject:export");
        return ApiResponse.success(
            service.exportCsv(
                request.tenantCode(),
                request.year(),
                request.versionCode(),
                request.format(),
                request.subjectCodes(),
                request.keyword(),
                request.category(),
                request.level(),
                request.status(),
                request.source(),
                request.leaf(),
                request.auxiliaryRule(),
                request.showParents()
            ),
            requestId()
        );
    }

    @GetMapping("/template")
    public ApiResponse<AccountingSubjectExportResponse> template(@RequestParam String format) {
        return ApiResponse.success(service.template(format), requestId());
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<AccountingSubjectImportResult> importCsv(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam(required = false) String versionCode,
        @RequestParam String requestKey,
        @RequestParam MultipartFile file
    ) throws java.io.IOException {
        permissionService.require("subject:import");
        String fileName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(java.util.Locale.ROOT);
        String format = fileName.endsWith(".xlsx") ? "XLSX" : fileName.endsWith(".csv") ? "CSV" : null;
        AccountingSubjectImportResult result = service.importSubjectBatch(tenantCode, year, versionCode, requestKey, format, file.getBytes());
        return ApiResponse.success(result, requestId());
    }

    @GetMapping("/import/batches")
    public ApiResponse<AccountingSubjectImportResult> importBatch(@RequestParam String tenantCode, @RequestParam String requestKey) {
        permissionService.require("subject:import");
        return ApiResponse.success(service.getSubjectImportBatch(tenantCode, requestKey), requestId());
    }

    @GetMapping("/{tenantCode}/{year}/{subjectCode}/delete-precheck")
    public ApiResponse<AccountingSubjectDeletePrecheckResponse> deletePrecheck(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String subjectCode,
        @RequestParam String versionCode,
        @RequestParam String expectedSubjectId
    ) {
        permissionService.require("subject:delete");
        return ApiResponse.success(service.deletePrecheck(tenantCode, year, versionCode, subjectCode, expectedSubjectId), requestId());
    }

    @DeleteMapping("/{tenantCode}/{year}/{subjectCode}")
    public ApiResponse<Void> delete(
        @PathVariable String tenantCode,
        @PathVariable int year,
        @PathVariable String subjectCode,
        @RequestParam(required = false) String versionCode,
        @RequestParam(required = false) String expectedSubjectId
    ) {
        permissionService.require("subject:delete");
        service.delete(tenantCode, year, versionCode, subjectCode, expectedSubjectId);
        return ApiResponse.success(null, requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
