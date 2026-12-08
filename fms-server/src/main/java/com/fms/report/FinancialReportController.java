package com.fms.report;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import java.util.List;
import java.io.IOException;
import org.springframework.http.MediaType;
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
@RequestMapping("/api/v1/reports")
public class FinancialReportController {
    private final FinancialReportService reportService;
    private final PermissionService permissionService;

    public FinancialReportController(FinancialReportService reportService, PermissionService permissionService) {
        this.reportService = reportService;
        this.permissionService = permissionService;
    }

    @GetMapping("/balance-sheet")
    public ApiResponse<FinancialReportResponse> balanceSheet(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month,
        @RequestParam(defaultValue = "MONTH") String periodType,
        @RequestParam(required = false) String templateCode
    ) {
        permissionService.require("report:trial_view");
        return ApiResponse.success(reportService.balanceSheet(tenantCode, year, month, periodType, templateCode), requestId());
    }

    @GetMapping("/profit-statement")
    public ApiResponse<FinancialReportResponse> profitStatement(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month,
        @RequestParam(defaultValue = "MONTH") String periodType,
        @RequestParam(required = false) String templateCode
    ) {
        permissionService.require("report:trial_view");
        return ApiResponse.success(reportService.profitStatement(tenantCode, year, month, periodType, templateCode), requestId());
    }

    @GetMapping("/cash-flow-statement")
    public ApiResponse<FinancialReportResponse> cashFlowStatement(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month,
        @RequestParam(defaultValue = "MONTH") String periodType,
        @RequestParam(required = false) String templateCode
    ) {
        permissionService.require("report:trial_view");
        return ApiResponse.success(reportService.cashFlowStatement(tenantCode, year, month, periodType, templateCode), requestId());
    }

    @GetMapping("/export")
    public ApiResponse<FinancialReportFileResponse> export(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month,
        @RequestParam String reportKind,
        @RequestParam(defaultValue = "MONTH") String periodType,
        @RequestParam(defaultValue = "csv") String format,
        @RequestParam(required = false) String templateCode
    ) {
        permissionService.require("report:trial_export");
        return ApiResponse.success(reportService.export(tenantCode, year, month, reportKind, periodType, format, templateCode), requestId());
    }

    @GetMapping("/snapshots/{snapshotId}/export")
    public ApiResponse<FinancialReportFileResponse> exportSnapshot(
        @PathVariable String snapshotId,
        @RequestParam(defaultValue = "xlsx") String format
    ) {
        permissionService.require("report:formal_export");
        return ApiResponse.success(reportService.exportSnapshot(snapshotId, format), requestId());
    }

    @PostMapping("/batch-export")
    public ApiResponse<FinancialReportFileResponse> batchExport(@RequestBody FinancialReportBatchExportRequest request) {
        if (request.items() != null) {
            boolean includesTrial = request.items().stream().anyMatch(item -> item.snapshotId() == null || item.snapshotId().isBlank());
            boolean includesFormal = request.items().stream().anyMatch(item -> item.snapshotId() != null && !item.snapshotId().isBlank());
            if (includesTrial) permissionService.require("report:trial_export");
            if (includesFormal) permissionService.require("report:formal_export");
        }
        return ApiResponse.success(reportService.batchExport(request), requestId());
    }

    @PostMapping("/print-audit")
    public ApiResponse<String> recordPrint(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month,
        @RequestParam String reportKind,
        @RequestParam(defaultValue = "MONTH") String periodType,
        @RequestParam(required = false) String snapshotId
    ) {
        permissionService.require(snapshotId == null || snapshotId.isBlank() ? "report:trial_print" : "report:formal_print");
        reportService.recordPrint(tenantCode, year, month, reportKind, periodType, snapshotId);
        return ApiResponse.success("已记录", requestId());
    }

    @PostMapping("/generate")
    public ApiResponse<FinancialReportResponse> generate(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month,
        @RequestParam String reportKind,
        @RequestParam(defaultValue = "MONTH") String periodType,
        @RequestParam(required = false) String templateCode
    ) {
        permissionService.require("report:formal_generate");
        return ApiResponse.success(reportService.generateFormalReport(tenantCode, year, month, reportKind, periodType, templateCode), requestId());
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<FinancialReportResponse> importReport(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam int month,
        @RequestParam String reportKind,
        @RequestParam(defaultValue = "MONTH") String periodType,
        @RequestParam String templateCode,
        @RequestParam MultipartFile file
    ) throws IOException {
        permissionService.require("report:formal_import");
        return ApiResponse.success(reportService.importFormalReport(
            tenantCode, year, month, reportKind, periodType, templateCode,
            file.getOriginalFilename(), file.getBytes()
        ), requestId());
    }

    @PutMapping("/cash-flow-statement/manual-items")
    public ApiResponse<FinancialReportResponse> saveCashFlowManualItem(@RequestBody CashFlowManualItemRequest request) {
        permissionService.require("report:cashflow_manual");
        return ApiResponse.success(reportService.saveCashFlowManualItem(request), requestId());
    }

    @GetMapping("/snapshots")
    public ApiResponse<List<FinancialReportResponse>> snapshots(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam(required = false) Integer month
    ) {
        permissionService.require("report:formal_view");
        return ApiResponse.success(month == null
            ? reportService.snapshots(tenantCode, year)
            : reportService.snapshots(tenantCode, year, month), requestId());
    }

    @PostMapping("/snapshots/{snapshotId}/review")
    public ApiResponse<FinancialReportResponse> reviewSnapshot(@PathVariable String snapshotId) {
        permissionService.require("report:formal_review");
        return ApiResponse.success(reportService.reviewSnapshot(snapshotId), requestId());
    }

    @PostMapping("/snapshots/{snapshotId}/lock")
    public ApiResponse<FinancialReportResponse> lockSnapshot(@PathVariable String snapshotId) {
        permissionService.require("report:formal_lock");
        return ApiResponse.success(reportService.lockSnapshot(snapshotId), requestId());
    }

    @PostMapping("/snapshots/{snapshotId}/unlock")
    public ApiResponse<FinancialReportResponse> unlockSnapshot(@PathVariable String snapshotId) {
        permissionService.require("report:formal_unlock");
        return ApiResponse.success(reportService.unlockSnapshot(snapshotId), requestId());
    }

    @PostMapping("/snapshots/{snapshotId}/void")
    public ApiResponse<FinancialReportResponse> voidSnapshot(@PathVariable String snapshotId) {
        permissionService.require("report:formal_void");
        return ApiResponse.success(reportService.voidSnapshot(snapshotId), requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
