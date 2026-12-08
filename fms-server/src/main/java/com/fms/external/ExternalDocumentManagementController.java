package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Internal session-authenticated read APIs for the external document pages. */
@RestController
@RequestMapping("/api/v1/external/documents")
public class ExternalDocumentManagementController {
    private final ExternalDocumentManagementService service;

    ExternalDocumentManagementController(ExternalDocumentManagementService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<ExternalDocumentManagementService.ExternalDocumentSummaryView>> list(
        @RequestParam(required = false) String source,
        @RequestParam(required = false) String sourceNo,
        @RequestParam(required = false) String documentStatus,
        @RequestParam(required = false) String requestOutcome,
        @RequestParam(required = false) String accountingStatus,
        @RequestParam(required = false) String documentType,
        @RequestParam(required = false) String businessDateFrom,
        @RequestParam(required = false) String businessDateTo,
        @RequestParam(required = false) Integer currentVersion,
        @RequestParam(required = false) String managementMode,
        @RequestParam(required = false) String voucherNo,
        @RequestParam(required = false) String exception,
        @RequestParam(required = false) Integer page,
        @RequestParam(required = false) Integer pageSize
    ) {
        if (requestOutcome == null && accountingStatus == null && documentType == null
            && businessDateFrom == null && businessDateTo == null && currentVersion == null && managementMode == null
            && voucherNo == null && exception == null && page == null && pageSize == null) {
            return ApiResponse.success(service.list(source, sourceNo, documentStatus), requestId());
        }
        return ApiResponse.success(service.list(
            source, sourceNo, documentStatus, requestOutcome, accountingStatus, documentType,
            businessDateFrom, businessDateTo,
            currentVersion == null ? null : currentVersion.toString(),
            managementMode, voucherNo, exception, page, pageSize
        ), requestId());
    }

    @GetMapping("/filter-options")
    public ApiResponse<ExternalDocumentManagementService.ExternalDocumentFilterOptions> filterOptions() {
        return ApiResponse.success(service.filterOptions(), requestId());
    }

    @GetMapping("/{documentId}")
    public ApiResponse<ExternalDocumentManagementService.ExternalDocumentDetailView> detail(
        @PathVariable long documentId
    ) {
        return ApiResponse.success(service.detail(documentId), requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
