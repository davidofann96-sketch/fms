package com.fms.asset;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/fixed-assets")
public class FixedAssetController {
    private final FixedAssetService service;
    private final FixedAssetAttachmentService attachmentService;
    private final FixedAssetFileService fileService;
    private final FixedAssetLabelService labelService;
    private final FixedAssetPostingService postingService;
    private final AssetWorkloadService workloadService;
    private final AssetDepreciationPreviewService depreciationPreviewService;
    private final AssetDepreciationPostingService depreciationPostingService;
    private final AssetDepreciationTaskService depreciationTaskService;
    private final AssetDisposalService disposalService;
    private final FixedAssetReportService reportService;
    private final AssetInventoryService inventoryService;
    private final PermissionService permissionService;

    public FixedAssetController(
        FixedAssetService service,
        FixedAssetAttachmentService attachmentService,
        FixedAssetFileService fileService,
        FixedAssetLabelService labelService,
        FixedAssetPostingService postingService,
        AssetWorkloadService workloadService,
        AssetDepreciationPreviewService depreciationPreviewService,
        AssetDepreciationPostingService depreciationPostingService,
        AssetDepreciationTaskService depreciationTaskService,
        AssetDisposalService disposalService,
        FixedAssetReportService reportService,
        AssetInventoryService inventoryService,
        PermissionService permissionService
    ) {
        this.service = service;
        this.attachmentService = attachmentService;
        this.fileService = fileService;
        this.labelService = labelService;
        this.postingService = postingService;
        this.workloadService = workloadService;
        this.depreciationPreviewService = depreciationPreviewService;
        this.depreciationPostingService = depreciationPostingService;
        this.depreciationTaskService = depreciationTaskService;
        this.disposalService = disposalService;
        this.reportService = reportService;
        this.inventoryService = inventoryService;
        this.permissionService = permissionService;
    }

    @GetMapping("/workloads")
    public ApiResponse<List<AssetWorkload>> workloads(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month
    ) {
        permissionService.require("asset_depreciation:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(workloadService.list(tenantCode, year, month), requestId());
    }

    @PostMapping("/workloads")
    public ApiResponse<AssetWorkload> saveWorkload(@RequestBody AssetWorkloadCommand command) {
        permissionService.require("asset_depreciation:rule:manage");
        ensureCurrentTenant(command.tenantCode());
        return ApiResponse.success(workloadService.save(command), requestId());
    }

    @GetMapping("/depreciation/preview")
    public ApiResponse<AssetDepreciationPreview> depreciationPreview(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month
    ) {
        permissionService.require("asset_depreciation:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(depreciationPreviewService.preview(tenantCode, year, month), requestId());
    }

    @PostMapping("/depreciation/post")
    public ApiResponse<AssetDepreciationPostingResult> postDepreciation(
        @Valid @RequestBody AssetDepreciationPostingRequest request
    ) {
        permissionService.require("asset_depreciation:execute");
        permissionService.require("voucher:create");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(depreciationPostingService.post(request), requestId());
    }

    @GetMapping("/depreciation/auto-setting")
    public ApiResponse<AssetDepreciationAutoSetting> depreciationAutoSetting(@RequestParam String tenantCode) {
        permissionService.require("asset_depreciation:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(depreciationTaskService.setting(tenantCode), requestId());
    }

    @PutMapping("/depreciation/auto-setting")
    public ApiResponse<AssetDepreciationAutoSetting> updateDepreciationAutoSetting(
        @Valid @RequestBody AssetDepreciationSettingRequest request
    ) {
        permissionService.require("asset_depreciation:rule:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(depreciationTaskService.updateSetting(request.tenantCode(), request.enabled(),
            request.checkYear(), request.checkMonth()), requestId());
    }

    @GetMapping("/depreciation/readiness")
    public ApiResponse<AssetDepreciationReadiness> depreciationReadiness(@RequestParam String tenantCode,
        @RequestParam int year, @RequestParam int month) {
        permissionService.require("asset_depreciation:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(depreciationTaskService.readiness(tenantCode, year, month), requestId());
    }

    @PostMapping("/depreciation/tasks/execute")
    public ApiResponse<AssetDepreciationTask> executeDepreciationTask(@Valid @RequestBody AssetDepreciationPostingRequest request) {
        permissionService.require("asset_depreciation:execute");
        permissionService.require("voucher:create");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(depreciationTaskService.execute(request.tenantCode(), request.year(), request.month(),
            "MANUAL", permissionService.currentPrincipal().username()), requestId());
    }

    @GetMapping("/depreciation/tasks")
    public ApiResponse<List<AssetDepreciationTask>> depreciationTasks(@RequestParam String tenantCode) {
        permissionService.require("asset_depreciation:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(depreciationTaskService.list(tenantCode), requestId());
    }

    @GetMapping("/depreciation/batches")
    public ApiResponse<List<AssetDepreciationPostingResult>> depreciationBatches(
        @RequestParam String tenantCode,
        @RequestParam(required = false) Integer year,
        @RequestParam(required = false) Integer month
    ) {
        permissionService.require("asset_depreciation:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(depreciationPostingService.listBatches(tenantCode, year, month), requestId());
    }

    @GetMapping("/depreciation/batches/{batchId}")
    public ApiResponse<AssetDepreciationPostingResult> depreciationBatchDetail(
        @PathVariable long batchId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("asset_depreciation:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(depreciationPostingService.batchDetail(tenantCode, batchId), requestId());
    }

    @PostMapping("/depreciation/batches/{batchId}/cancel")
    public ApiResponse<AssetDepreciationPostingResult> cancelDepreciationBatch(
        @PathVariable long batchId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("asset_depreciation:adjust");
        permissionService.require("voucher:void");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(depreciationTaskService.cancel(tenantCode, batchId), requestId());
    }

    @GetMapping
    public ApiResponse<List<FixedAsset>> list(@RequestParam String tenantCode) {
        permissionService.require("asset:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.list(tenantCode), requestId());
    }

    @GetMapping("/template")
    public ApiResponse<FixedAssetFileResponse> template(@RequestParam String format) {
        permissionService.require("asset:export");
        return ApiResponse.success(fileService.template(format), requestId());
    }

    @PostMapping("/export")
    public ApiResponse<FixedAssetFileResponse> export(@Valid @RequestBody FixedAssetExportRequest request) {
        permissionService.require("asset:export");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(fileService.export(request), requestId());
    }

    @GetMapping("/reports")
    public ApiResponse<FixedAssetReportResponse> report(
        @RequestParam String tenantCode,
        @RequestParam String type,
        @RequestParam(required = false) Integer year,
        @RequestParam(required = false) Integer month,
        @RequestParam(required = false) List<Integer> months,
        @RequestParam(required = false, defaultValue = "") String keyword,
        @RequestParam(required = false, defaultValue = "") String categoryCode,
        @RequestParam(required = false, defaultValue = "") String departmentCode,
        @RequestParam(required = false, defaultValue = "") String status
    ) {
        permissionService.require("asset:report:view");
        ensureCurrentTenant(tenantCode);
        FixedAssetReportQuery query = new FixedAssetReportQuery(
            type, tenantCode, year, month, keyword, categoryCode, departmentCode, status
        );
        return ApiResponse.success(months == null || months.isEmpty()
            ? reportService.report(query) : reportService.reportRange(query, months), requestId());
    }

    @GetMapping("/reports/export")
    public ApiResponse<FixedAssetFileResponse> exportReport(
        @RequestParam String tenantCode,
        @RequestParam String type,
        @RequestParam String format,
        @RequestParam(required = false) Integer year,
        @RequestParam(required = false) Integer month,
        @RequestParam(required = false) List<Integer> months,
        @RequestParam(required = false, defaultValue = "") String keyword,
        @RequestParam(required = false, defaultValue = "") String categoryCode,
        @RequestParam(required = false, defaultValue = "") String departmentCode,
        @RequestParam(required = false, defaultValue = "") String status
    ) {
        permissionService.require("asset:report:view");
        permissionService.require("asset:export");
        ensureCurrentTenant(tenantCode);
        FixedAssetReportQuery query = new FixedAssetReportQuery(
            type, tenantCode, year, month, keyword, categoryCode, departmentCode, status
        );
        return ApiResponse.success(months == null || months.isEmpty()
            ? reportService.export(query, format) : reportService.exportRange(query, months, format), requestId());
    }

    @GetMapping("/inventories")
    public ApiResponse<List<AssetInventoryResult>> inventories(@RequestParam String tenantCode) {
        permissionService.require("asset:inventory");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(inventoryService.list(tenantCode), requestId());
    }

    @PostMapping("/inventories")
    public ApiResponse<AssetInventoryResult> createInventory(@Valid @RequestBody AssetInventoryCreateRequest request) {
        permissionService.require("asset:inventory");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(inventoryService.create(request), requestId());
    }

    @GetMapping("/inventories/{inventoryId}")
    public ApiResponse<AssetInventoryResult> inventoryDetail(
        @PathVariable long inventoryId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("asset:inventory");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(inventoryService.detail(tenantCode, inventoryId), requestId());
    }

    @PutMapping("/inventories/{inventoryId}/items")
    public ApiResponse<AssetInventoryResult> saveInventoryItems(
        @PathVariable long inventoryId,
        @Valid @RequestBody AssetInventoryItemsRequest request
    ) {
        permissionService.require("asset:inventory");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(inventoryService.saveItems(inventoryId, request), requestId());
    }

    @PostMapping("/inventories/{inventoryId}/differences/{itemId}/voucher")
    public ApiResponse<AssetInventoryVoucherResult> createInventoryDifferenceVoucher(
        @PathVariable long inventoryId,
        @PathVariable long itemId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("asset:inventory");
        permissionService.require("voucher:create");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(inventoryService.createDifferenceVoucher(
            new AssetInventoryVoucherRequest(tenantCode, itemId)
        ), requestId());
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<FixedAssetImportReceipt> importFile(
        @RequestParam String tenantCode,
        @RequestParam String requestKey,
        @RequestParam String batchId,
        @RequestParam("file") MultipartFile file
    ) throws java.io.IOException {
        permissionService.require("asset:import");
        ensureCurrentTenant(tenantCode);
        String name = file.getOriginalFilename();
        boolean excel = name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx");
        return ApiResponse.success(fileService.confirmFile(tenantCode, requestKey, batchId, file.getBytes(), excel), requestId());
    }

    @PostMapping(value = "/import/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<FixedAssetImportPreview> previewImportFile(
        @RequestParam String tenantCode,
        @RequestParam String requestKey,
        @RequestParam("file") MultipartFile file
    ) throws java.io.IOException {
        permissionService.require("asset:import");
        ensureCurrentTenant(tenantCode);
        String name = file.getOriginalFilename();
        boolean excel = name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx");
        return ApiResponse.success(fileService.previewFile(tenantCode, requestKey, file.getBytes(), excel), requestId());
    }

    @PostMapping("/import/paste/preview")
    public ApiResponse<FixedAssetImportPreview> previewPasteImport(
        @RequestParam String requestKey, @Valid @RequestBody FixedAssetPasteRequest request
    ) {
        permissionService.require("asset:import");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(fileService.previewPaste(request.tenantCode(), requestKey, request.content()), requestId());
    }

    @PostMapping("/import/paste")
    public ApiResponse<FixedAssetImportReceipt> pasteImport(
        @RequestParam String requestKey, @RequestParam String batchId, @Valid @RequestBody FixedAssetPasteRequest request
    ) {
        permissionService.require("asset:import");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(fileService.confirmPaste(request.tenantCode(), requestKey, batchId, request.content()), requestId());
    }

    @GetMapping("/import/result")
    public ApiResponse<FixedAssetImportReceipt> importResult(
        @RequestParam String tenantCode, @RequestParam String requestKey, @RequestParam String batchId
    ) {
        permissionService.require("asset:import");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(fileService.importReceipt(tenantCode, requestKey, batchId), requestId());
    }

    @GetMapping("/{assetId}/label-target")
    public ResponseEntity<ApiResponse<FixedAsset>> scanLabelTarget(@PathVariable long assetId, @RequestParam String tenantCode) {
        requireLabelView(tenantCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(labelService.scanTarget(tenantCode, assetId), requestId()));
    }

    private void requireLabelView(String tenantCode) {
        ensureCurrentTenant(tenantCode);
        var principal = permissionService.currentPrincipal();
        if (principal.isCrossTenant() || !tenantCode.equals(principal.homeTenantCode())) {
            throw new BusinessException(403101, "资产标签只开放当前本企业范围", HttpStatus.FORBIDDEN);
        }
        permissionService.requireCurrentHomeAction("asset:view", tenantCode);
    }

    @PostMapping("/{assetId}/posting/preview")
    public ApiResponse<FixedAssetPostingPreview> previewPosting(
        @PathVariable long assetId,
        @Valid @RequestBody FixedAssetPostingRequest request
    ) {
        permissionService.require("asset:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(postingService.preview(assetId, request), requestId());
    }

    @PostMapping("/{assetId}/posting/confirm")
    public ApiResponse<FixedAssetPostingStatus> confirmPosting(
        @PathVariable long assetId,
        @Valid @RequestBody FixedAssetPostingRequest request
    ) {
        permissionService.require("asset:manage");
        permissionService.require("voucher:create");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(postingService.confirm(assetId, request), requestId());
    }

    @GetMapping("/{assetId}/posting")
    public ApiResponse<FixedAssetPostingStatus> postingStatus(
        @PathVariable long assetId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("asset:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(postingService.status(assetId, tenantCode), requestId());
    }

    @PostMapping("/{assetId}/posting/sync")
    public ApiResponse<FixedAssetPostingStatus> synchronizePosting(
        @PathVariable long assetId,
        @Valid @RequestBody FixedAssetPostingSyncRequest request
    ) {
        permissionService.require("asset:manage");
        permissionService.require("voucher:edit");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(postingService.synchronize(assetId, request), requestId());
    }

    @PostMapping("/{assetId}/disposal")
    public ApiResponse<AssetDisposalResult> disposeAsset(
        @PathVariable long assetId,
        @Valid @RequestBody AssetDisposalRequest request
    ) {
        permissionService.require("asset:dispose");
        permissionService.require("voucher:create");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(disposalService.dispose(assetId, request), requestId());
    }

    @GetMapping("/{assetId}")
    public ApiResponse<FixedAsset> detail(@PathVariable long assetId, @RequestParam String tenantCode) {
        permissionService.require("asset:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.detail(tenantCode, assetId), requestId());
    }

    @PostMapping
    public ApiResponse<FixedAsset> create(@Valid @RequestBody FixedAssetCommand command) {
        permissionService.require("asset:manage");
        ensureCurrentTenant(command.tenantCode());
        return ApiResponse.success(service.create(command), requestId());
    }

    @PutMapping("/{assetId}")
    public ApiResponse<FixedAsset> update(
        @PathVariable long assetId,
        @Valid @RequestBody FixedAssetCommand command
    ) {
        permissionService.require("asset:manage");
        ensureCurrentTenant(command.tenantCode());
        return ApiResponse.success(service.update(command.tenantCode(), assetId, command), requestId());
    }

    @GetMapping("/{assetId}/delete-precheck")
    public ResponseEntity<ApiResponse<FixedAssetService.DeletePrecheck>> deletePrecheck(
        @PathVariable long assetId, @RequestParam String tenantCode
    ) {
        permissionService.require("asset:manage");
        ensureCurrentTenant(tenantCode);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.deletePrecheck(tenantCode, assetId), requestId()));
    }

    @DeleteMapping("/{assetId}")
    public ApiResponse<Void> delete(@PathVariable long assetId, @RequestParam String tenantCode) {
        permissionService.require("asset:manage");
        ensureCurrentTenant(tenantCode);
        service.delete(tenantCode, assetId);
        return ApiResponse.success(null, requestId());
    }

    @GetMapping("/dimension-config")
    public ApiResponse<List<String>> dimensionConfig(@RequestParam String tenantCode) {
        permissionService.require("asset:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.dimensionConfig(tenantCode), requestId());
    }

    @PutMapping("/dimension-config")
    public ApiResponse<List<String>> updateDimensionConfig(@Valid @RequestBody FixedAssetDimensionConfigRequest request) {
        permissionService.require("asset:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(service.updateDimensionConfig(request.tenantCode(), request.dimensionCodes()), requestId());
    }

    @PostMapping("/{assetId}/attachments")
    public ApiResponse<AssetAttachment> uploadAttachment(
        @PathVariable long assetId,
        @RequestParam String tenantCode,
        @RequestParam("file") MultipartFile file
    ) throws java.io.IOException {
        permissionService.require("asset:manage");
        ensureCurrentTenant(tenantCode);
        FixedAssetAttachmentService.requireUploadSize(file.getSize());
        return ApiResponse.success(attachmentService.add(
            tenantCode,
            assetId,
            file.getOriginalFilename(),
            file.getContentType(),
            file.getBytes()
        ), requestId());
    }

    @GetMapping("/{assetId}/attachments")
    public ApiResponse<List<AssetAttachment>> listAttachments(
        @PathVariable long assetId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("asset:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(attachmentService.list(tenantCode, assetId), requestId());
    }

    @GetMapping("/{assetId}/attachments/{attachmentId}/file")
    public ResponseEntity<ByteArrayResource> downloadAttachment(
        @PathVariable long assetId,
        @PathVariable long attachmentId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("asset:view");
        ensureCurrentTenant(tenantCode);
        var file = attachmentService.download(tenantCode, assetId, attachmentId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType(file.contentType())).contentLength(file.content().length)
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options", "nosniff")
            .body(new ByteArrayResource(file.content()));
    }

    @DeleteMapping("/{assetId}/attachments/{attachmentId}")
    public ApiResponse<Void> deleteAttachment(
        @PathVariable long assetId,
        @PathVariable long attachmentId,
        @RequestParam String tenantCode
    ) {
        permissionService.require("asset:manage");
        ensureCurrentTenant(tenantCode);
        attachmentService.delete(tenantCode, assetId, attachmentId);
        return ApiResponse.success(null, requestId());
    }

    private void ensureCurrentTenant(String tenantCode) {
        if (!permissionService.currentPrincipal().tenantCode().equals(tenantCode)) {
            throw new BusinessException(4616, "不能访问其他企业的资产卡片", HttpStatus.FORBIDDEN);
        }
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? null : RequestContextHolder.get().requestId();
    }
}
