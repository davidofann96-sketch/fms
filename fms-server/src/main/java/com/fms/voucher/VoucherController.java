package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.report.CashFlowItemOptionResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/vouchers")
public class VoucherController {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(VoucherController.class);
    private final VoucherService voucherService;
    private final PermissionService permissionService;
    private final com.fms.audit.CrossTenantBusinessReadAuditService crossReadAudit;

    public VoucherController(VoucherService voucherService, PermissionService permissionService) {
        this(voucherService, permissionService, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public VoucherController(VoucherService voucherService, PermissionService permissionService,
        com.fms.audit.CrossTenantBusinessReadAuditService crossReadAudit) {
        this.voucherService = voucherService;
        this.permissionService = permissionService;
        this.crossReadAudit = crossReadAudit;
    }

    @GetMapping(params = "!page")
    public ApiResponse<?> list(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam(required = false) Integer month,
        @RequestParam(required = false) String typeCode
    ) {
        if (typeCode != null) {
            throw new BusinessException(2400, "按凭证类型编码筛选须使用分页", HttpStatus.BAD_REQUEST);
        }
        var principal = permissionService.currentPrincipal();
        if (principal != null && principal.isCrossTenant()) {
            if (crossReadAudit == null) throw new IllegalStateException("跨企凭证读取审计未装配");
            return ApiResponse.success(crossReadAudit.withVoucherReviewList(tenantCode,
                proof -> voucherService.listCrossVoucherReview(proof, tenantCode, year, month)), requestId());
        }
        permissionService.require("voucher:view");
        return ApiResponse.success(voucherService.listVisible(tenantCode, year, month), requestId());
    }

    @GetMapping(params = "page")
    public ApiResponse<VoucherService.VisibleVoucherPage> page(
        @RequestParam String tenantCode, @ModelAttribute VoucherListQuery filters
    ) {
        permissionService.require("voucher:view");
        return ApiResponse.success(voucherService.pageVisible(tenantCode, filters), requestId());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> invalidRequestParameter() {
        return ResponseEntity.badRequest().body(ApiResponse.failure(4002, "请求参数不合法", requestId()));
    }

    @GetMapping("/number-check")
    public ApiResponse<VoucherService.VoucherNumberCheck> checkNumbers(@RequestParam String tenantCode,
        @RequestParam int year, @RequestParam int month, @RequestParam String typeCode) {
        permissionService.require("voucher:view");
        return ApiResponse.success(voucherService.checkNumbers(tenantCode, year, month, typeCode), requestId());
    }

    @GetMapping("/types")
    public ApiResponse<List<VoucherTypeResponse>> listTypes(@RequestParam String tenantCode) {
        permissionService.require("voucher:view");
        return ApiResponse.success(voucherService.listTypes(tenantCode), requestId());
    }

    @GetMapping("/cash-flow-items")
    public ApiResponse<List<CashFlowItemOptionResponse>> cashFlowItems(@RequestParam String tenantCode) {
        permissionService.require("voucher:view");
        return ApiResponse.success(voucherService.cashFlowItems(tenantCode), requestId());
    }

    @PostMapping("/types")
    public ApiResponse<VoucherTypeResponse> saveType(@Valid @RequestBody VoucherTypeRequest request) {
        permissionService.require("voucher:create");
        return ApiResponse.success(voucherService.saveType(request), requestId());
    }

    @PutMapping("/types/{typeCode}")
    public ApiResponse<VoucherTypeResponse> updateType(
        @PathVariable String typeCode,
        @Valid @RequestBody VoucherTypeRequest request
    ) {
        permissionService.require("voucher:edit");
        return ApiResponse.success(voucherService.updateType(typeCode, request), requestId());
    }

    @PutMapping("/batch/review")
    public ApiResponse<?> batchReview(@Valid @RequestBody VoucherBatchRequest request) {
        var principal = permissionService.currentPrincipal();
        if (principal != null && principal.isCrossTenant()) {
            if (crossReadAudit == null) throw new IllegalStateException("跨企凭证复核审计未装配");
            return ApiResponse.success(crossReadAudit.withVoucherReviewBatchApproval(principal.tenantCode(),
                proof -> voucherService.batchCrossVoucherReview(proof, request)), requestId());
        }
        permissionService.require("voucher:review");
        return ApiResponse.success(voucherService.batchReviewResults(request), requestId());
    }

    @PutMapping("/batch/submit")
    public ApiResponse<List<VoucherBatchItemResult>> batchSubmit(@Valid @RequestBody VoucherBatchRequest request) {
        permissionService.require("voucher:submit");
        return ApiResponse.success(voucherService.batchSubmitResults(request), requestId());
    }

    @PutMapping("/batch/post")
    public ApiResponse<List<VoucherBatchItemResult>> batchPost(@Valid @RequestBody VoucherBatchRequest request) {
        permissionService.require("voucher:post");
        return ApiResponse.success(voucherService.batchPostResults(request), requestId());
    }

    @PutMapping("/batch/void")
    public ApiResponse<List<VoucherBatchItemResult>> batchVoid(@Valid @RequestBody VoucherBatchRequest request) {
        permissionService.require("voucher:void");
        return ApiResponse.success(voucherService.batchVoidResults(request), requestId());
    }

    @PutMapping("/batch/restore")
    public ApiResponse<List<VoucherBatchItemResult>> batchRestore(@Valid @RequestBody VoucherBatchRequest request) {
        permissionService.require("voucher:restore");
        return ApiResponse.success(voucherService.batchRestoreResults(request), requestId());
    }

    @GetMapping("/{voucherId}")
    public ApiResponse<?> detail(@PathVariable long voucherId) {
        var principal = permissionService.currentPrincipal();
        if (principal != null && principal.isCrossTenant()) {
            if (crossReadAudit == null) throw new IllegalStateException("跨企凭证读取审计未装配");
            return ApiResponse.success(crossReadAudit.withVoucherReviewDetail(principal.tenantCode(),
                proof -> voucherService.detailCrossVoucherReview(proof, voucherId)), requestId());
        }
        permissionService.require("voucher:view");
        return ApiResponse.success(voucherService.detailWithOperationHistory(voucherId), requestId());
    }

    @PostMapping
    public ApiResponse<?> create(@Valid @RequestBody VoucherCreateRequest request) {
        permissionService.require("voucher:create");
        return mutationResponse(voucherService.createManualDraft(new ManualDraftCreation(request, permissionService.currentPrincipal())));
    }

    /** 仅普通制单入口在验证请求和权限后签发，独立复制也在该入口保存。 */
    public static final class ManualDraftCreation {
        private final VoucherCreateRequest request;
        private final JwtUserPrincipal principal;

        private ManualDraftCreation(VoucherCreateRequest request, JwtUserPrincipal principal) {
            this.request = request;
            this.principal = principal;
        }

        VoucherCreateRequest request() { return request; }

        boolean matchesPrincipal(JwtUserPrincipal current) {
            return principal != null && principal == current && !principal.isCrossTenant()
                && request.tenantCode().equals(principal.homeTenantCode());
        }

        boolean matchesWriter(String tenantCode, Long creatorUserId) {
            return principal != null && creatorUserId != null && creatorUserId == principal.userId()
                && tenantCode.equals(request.tenantCode()) && tenantCode.equals(principal.homeTenantCode());
        }
    }

    @PutMapping("/{voucherId}")
    public ApiResponse<?> update(@PathVariable long voucherId, @Valid @RequestBody VoucherCreateRequest request) {
        permissionService.require("voucher:edit");
        return mutationResponse(voucherService.update(voucherId, request));
    }

    @PutMapping("/{voucherId}/review")
    public ApiResponse<?> review(@PathVariable long voucherId, @RequestParam(required = false) Integer expectedVersion) {
        var principal = permissionService.currentPrincipal();
        if (principal != null && principal.isCrossTenant()) {
            if (crossReadAudit == null) throw new IllegalStateException("跨企凭证复核审计未装配");
            return ApiResponse.success(crossReadAudit.withVoucherReviewApproval(principal.tenantCode(),
                proof -> voucherService.writeCrossVoucherReview(proof, voucherId, expectedVersion)), requestId());
        }
        permissionService.require("voucher:review");
        return mutationResponse(voucherService.review(voucherId, expectedVersion));
    }

    @PutMapping("/{voucherId}/submit")
    public ApiResponse<?> submit(@PathVariable long voucherId) {
        permissionService.require("voucher:submit");
        return mutationResponse(voucherService.submit(voucherId));
    }

    @PutMapping("/{voucherId}/return")
    public ApiResponse<?> rejectReview(@PathVariable long voucherId, @RequestParam Integer expectedVersion,
        @RequestBody ReviewReturnRequest request) {
        String reason = request.reason() != null && request.reason().isTextual() ? request.reason().textValue() : null;
        var principal = permissionService.currentPrincipal();
        if (principal != null && principal.isCrossTenant()) {
            if (crossReadAudit == null) throw new IllegalStateException("跨企凭证退回审计未装配");
            return ApiResponse.success(crossReadAudit.withVoucherReviewReturn(principal.tenantCode(),
                proof -> voucherService.writeCrossVoucherReview(proof, voucherId, expectedVersion, reason)), requestId());
        }
        permissionService.require("voucher:review");
        return mutationResponse(voucherService.rejectReview(voucherId, expectedVersion, reason));
    }

    @PutMapping("/{voucherId}/return-to-draft")
    public ApiResponse<?> cancelReview(@PathVariable long voucherId, @RequestParam Integer expectedVersion) {
        permissionService.require("voucher:review");
        return mutationResponse(voucherService.cancelReview(voucherId, expectedVersion));
    }

    public record ReviewReturnRequest(JsonNode reason) { }

    @PutMapping("/{voucherId}/post")
    public ApiResponse<?> post(@PathVariable long voucherId) {
        permissionService.require("voucher:post");
        return mutationResponse(voucherService.post(voucherId));
    }

    @PutMapping("/{voucherId}/void")
    public ApiResponse<?> voidVoucher(@PathVariable long voucherId) {
        permissionService.require("voucher:void");
        return mutationResponse(voucherService.voidVoucher(voucherId));
    }

    @PutMapping("/{voucherId}/restore")
    public ApiResponse<?> restoreVoucher(@PathVariable long voucherId) {
        permissionService.require("voucher:restore");
        return mutationResponse(voucherService.restoreVoucher(voucherId));
    }

    @GetMapping("/{voucherId}/delete-precheck")
    public ApiResponse<VoucherService.VoucherDeletePrecheck> deletePrecheck(@PathVariable long voucherId) {
        permissionService.require("voucher:delete");
        return ApiResponse.success(voucherService.deletePrecheck(voucherId), requestId());
    }

    @DeleteMapping("/{voucherId}/force")
    public ApiResponse<Void> deletePermanently(@PathVariable long voucherId,
        @RequestParam(required = false) String confirmed, @RequestParam(required = false) String expectedImpact) {
        permissionService.require("voucher:delete");
        voucherService.confirmPermanentDelete(voucherId, confirmed, expectedImpact);
        return ApiResponse.success(null, requestId());
    }

    @PostMapping("/{voucherId}/red-reversal")
    public ApiResponse<?> redReversal(@PathVariable long voucherId) {
        permissionService.require("voucher:view");
        permissionService.require("voucher:void");
        return mutationResponse(voucherService.redReversal(voucherId));
    }

    private ApiResponse<?> mutationResponse(VoucherResponse written) {
        try {
            return ApiResponse.success(voucherService.visibleMutationResult(written), requestId());
        } catch (RuntimeException unavailable) {
            // 写事务已完成，详情无法证明时仍返回原提交的最小结果。
            if (!(unavailable instanceof BusinessException)) {
                LOG.warn("凭证写入成功，详情无法投影，requestId={}，异常类型={}", requestId(), unavailable.getClass().getSimpleName());
            }
            return ApiResponse.success(new VoucherMutationReceipt(Long.toString(written.voucherId()),
                written.internalNo(), written.formalNo(), written.status(), written.draftRevision()), requestId());
        }
    }

    public record VoucherMutationReceipt(String voucherId, String internalNo, String formalNo, String status,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String draftRevision) { }

    @GetMapping("/template")
    public ApiResponse<VoucherFileResponse> template(@RequestParam String format) {
        permissionService.require("voucher:import");
        return ApiResponse.success(voucherService.template(format), requestId());
    }

    @PostMapping(value = {"/imports", "/import"}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<VoucherImportBatchResult>> importFile(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month,
        @RequestParam String requestKey,
        @RequestParam String templateVersion,
        @RequestParam MultipartFile file
    ) throws java.io.IOException {
        permissionService.require("voucher:import");
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        var format = name.toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx")
            ? VoucherImportFile.Format.XLSX : VoucherImportFile.Format.CSV;
        return importResponse(voucherService.submitVoucherImport(tenantCode, year, month, requestKey,
            templateVersion, format, file.getBytes()));
    }

    @PostMapping("/paste-csv")
    public ResponseEntity<ApiResponse<VoucherImportBatchResult>> pasteCsv(@Valid @RequestBody VoucherImportPasteRequest request) {
        permissionService.require("voucher:import");
        return importResponse(voucherService.submitVoucherImport(request.tenantCode(), request.year(), request.month(),
            request.requestKey(), request.templateVersion(), VoucherImportFile.Format.PASTE,
            VoucherImportFile.pasteBytes(request.content())));
    }

    @GetMapping("/imports/{batchId}")
    public ResponseEntity<ApiResponse<VoucherImportBatchResult>> importResult(@PathVariable long batchId,
        @RequestParam String tenantCode) {
        permissionService.require("voucher:import");
        return importResponse(voucherService.getVoucherImport(tenantCode, batchId));
    }

    private ResponseEntity<ApiResponse<VoucherImportBatchResult>> importResponse(VoucherImportBatchResult result) {
        return ResponseEntity.status("PROCESSING".equals(result.status()) ? HttpStatus.ACCEPTED : HttpStatus.OK)
            .body(ApiResponse.success(result, requestId()));
    }

    @PostMapping("/export")
    public ApiResponse<VoucherFileResponse> export(@Valid @RequestBody VoucherExportRequest request) {
        permissionService.require("voucher:export");
        return ApiResponse.success(voucherService.export(
            request.tenantCode(), request.year(), request.month(), request.format(), request.voucherIds()
        ), requestId());
    }

    @GetMapping("/templates")
    public ApiResponse<List<JsonNode>> listTemplates(@RequestParam String tenantCode, @RequestParam int year,
        @RequestParam(required = false) String templateId, @RequestParam(required = false) String templateVersionNo,
        @RequestParam(defaultValue = "false") boolean archived) {
        permissionService.require("voucher_template:view");
        return ApiResponse.success(voucherService.listTemplates(tenantCode, year, templateId, templateVersionNo, archived), requestId());
    }

    @PostMapping("/templates")
    public ApiResponse<VoucherTemplateResponse> saveTemplate(@Valid @RequestBody VoucherTemplateCreateRequest request) {
        permissionService.require("voucher_template:manage");
        return ApiResponse.success(voucherService.saveTemplate(request), requestId());
    }

    @DeleteMapping("/templates/{templateId}")
    public ApiResponse<Void> deleteTemplate(@PathVariable long templateId, @RequestParam String tenantCode) {
        permissionService.require("voucher_template:manage");
        voucherService.deleteTemplate(templateId, tenantCode);
        return ApiResponse.success(null, requestId());
    }

    @GetMapping("/summaries")
    public ApiResponse<List<VoucherSummaryResponse>> listSummaries(
        @RequestParam String tenantCode,
        @RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "false") boolean includeDisabled
    ) {
        return ApiResponse.success(voucherService.listSummaries(tenantCode, keyword, includeDisabled), requestId());
    }

    @PostMapping("/summaries")
    public ApiResponse<VoucherSummaryResponse> saveSummary(@Valid @RequestBody VoucherSummarySaveRequest request) {
        permissionService.require("voucher:create");
        return ApiResponse.success(voucherService.saveSummary(request), requestId());
    }

    @PutMapping("/summaries/{summaryId}")
    public ApiResponse<VoucherSummaryResponse> updateSummary(
        @PathVariable long summaryId,
        @Valid @RequestBody VoucherSummarySaveRequest request
    ) {
        permissionService.require("voucher:edit");
        return ApiResponse.success(voucherService.updateSummary(summaryId, request), requestId());
    }

    @PutMapping("/summaries/{summaryId}/status")
    public ApiResponse<VoucherSummaryResponse> updateSummaryStatus(
        @PathVariable long summaryId,
        @Valid @RequestBody VoucherSummaryStatusRequest request
    ) {
        permissionService.require("voucher:delete");
        return ApiResponse.success(voucherService.updateSummaryStatus(summaryId, request), requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
