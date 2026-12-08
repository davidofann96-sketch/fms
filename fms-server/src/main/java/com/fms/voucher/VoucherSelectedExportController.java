package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.ibatis.exceptions.PersistenceException;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/vouchers/exports")
public final class VoucherSelectedExportController {
    private final VoucherSelectedExportService exports;

    public VoucherSelectedExportController(VoucherSelectedExportService exports) {
        this.exports = exports;
    }

    public record Request(@NotBlank String tenantCode, @NotBlank String requestKey,
        @JsonDeserialize(using = VoucherPeriodInput.class) int year,
        @JsonDeserialize(using = VoucherPeriodInput.class) Integer month,
        @NotBlank String format, @NotEmpty List<JsonNode> voucherIds) {}

    @PostMapping
    public ResponseEntity<ApiResponse<VoucherSelectedExportService.ExportResult>> create(@Valid @RequestBody Request request) {
        var result = exports.create(request.tenantCode(), request.requestKey(), request.year(), request.month(),
            request.format(), request.voucherIds());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(result, requestId()));
    }

    @GetMapping("/{exportId}/file")
    public ResponseEntity<ByteArrayResource> download(@PathVariable String exportId) {
        var file = exports.download(exportId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType(file.contentType())).contentLength(file.body().length)
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options", "nosniff")
            .body(new ByteArrayResource(file.body()));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> failure(BusinessException failure) {
        return ResponseEntity.status(failure.status()).cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(failure.code(), failure.getMessage(), requestId()));
    }

    @ExceptionHandler({TenantLifecycleFenceException.class, DataAccessException.class, PersistenceException.class,
        TransactionException.class})
    public ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(1090, "凭证导出结果暂不可核，请使用原请求核实", requestId()));
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
