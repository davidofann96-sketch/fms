package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import java.util.List;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/external/v1")
public class ExternalDocumentController {
    private final ExternalDocumentService service;
    private final ExternalDocumentQueryService queryService;

    public ExternalDocumentController(
        ExternalDocumentService service,
        ExternalDocumentQueryService queryService
    ) {
        this.service = service;
        this.queryService = queryService;
    }
    @PostMapping("/document")
    public ApiResponse<ExternalDocumentResponse> create(
        @RequestBody ExternalDocumentRequest request,
        HttpServletRequest servletRequest
    ) {
        ExternalApiErrorResponse.bind(servletRequest, request);
        byte[] rawBody = servletRequest instanceof ExternalCachedBodyHttpServletRequest cached ? cached.body() : null;
        return ApiResponse.success(service.create(request, rawBody), RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId());
    }
    @PostMapping("/document/batch")
    public ApiResponse<ExternalDocumentBatchResponse> batch(@RequestBody List<ExternalDocumentRequest> requests) {
        return ApiResponse.success(service.batch(requests), RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId());
    }
    @GetMapping("/document/status")
    public ApiResponse<ExternalDocumentResponse> status(@RequestParam("source_no") String sourceNo) {
        return ApiResponse.success(service.status(sourceNo), RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId());
    }

    @GetMapping("/requests/{requestId}")
    public ApiResponse<ExternalDocumentQueryService.RequestStatusView> requestStatus(
        @PathVariable String requestId,
        HttpServletRequest servletRequest
    ) {
        ExternalApiErrorResponse.bind(servletRequest, requestId, "", null);
        return ApiResponse.success(
            queryService.findByRequestId(principal(), requestId),
            traceRequestId()
        );
    }

    @GetMapping("/documents/{sourceNo}")
    public ApiResponse<ExternalDocumentQueryService.DocumentStatusView> documentStatus(
        @PathVariable String sourceNo,
        HttpServletRequest servletRequest
    ) {
        ExternalApiErrorResponse.bind(servletRequest, "", sourceNo, null);
        return ApiResponse.success(
            queryService.findBySourceNo(principal(), sourceNo),
            traceRequestId()
        );
    }

    @GetMapping("/document-changes")
    public ApiResponse<ExternalDocumentQueryService.ChangePage> changes(
        @RequestParam(defaultValue = "0") long cursor,
        @RequestParam(defaultValue = "100") int limit
    ) {
        return ApiResponse.success(queryService.changesAfter(principal(), cursor, limit), traceRequestId());
    }

    private ExternalApiPrincipal principal() {
        Object value = org.springframework.security.core.context.SecurityContextHolder.getContext()
            .getAuthentication() == null
            ? null
            : org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        if (value instanceof ExternalApiPrincipal principal) return principal;
        throw new com.fms.common.exception.BusinessException(
            4801, "外部接口鉴权失败", org.springframework.http.HttpStatus.UNAUTHORIZED
        );
    }

    private String traceRequestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
