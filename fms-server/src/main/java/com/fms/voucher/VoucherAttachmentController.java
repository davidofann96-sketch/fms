package com.fms.voucher;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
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
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/vouchers/{voucherId}/attachments")
public final class VoucherAttachmentController {
    private final VoucherAttachmentService attachments;

    public VoucherAttachmentController(VoucherAttachmentService attachments) {
        this.attachments = attachments;
    }

    public record UnlinkRequest(@NotBlank String expectedDraftRevision, @NotBlank String operationId,
        @NotBlank @Size(max = 500) String reason) {}

    @GetMapping
    public ResponseEntity<ApiResponse<List<VoucherAttachmentService.Attachment>>> list(@PathVariable long voucherId) {
        return success(attachments.list(voucherId));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<VoucherAttachmentService.Result>> upload(@PathVariable long voucherId,
        @RequestParam String expectedDraftRevision, @RequestParam String operationId,
        @RequestParam MultipartFile file) throws IOException {
        if (file.isEmpty() || file.getSize() > VoucherAttachmentService.MAX_FILE_BYTES) {
            throw new BusinessException(4001, "附件不能为空，单个附件不得超过10 MiB", HttpStatus.BAD_REQUEST);
        }
        return success(attachments.upload(voucherId, file.getOriginalFilename(), file.getBytes(),
            expectedDraftRevision, operationId));
    }

    @DeleteMapping("/{attachmentId}")
    public ResponseEntity<ApiResponse<VoucherAttachmentService.Result>> unlink(@PathVariable long voucherId,
        @PathVariable String attachmentId, @Valid @RequestBody UnlinkRequest request) {
        return success(attachments.unlink(voucherId, attachmentId, request.expectedDraftRevision(),
            request.operationId(), request.reason()));
    }

    @GetMapping("/{attachmentId}/file")
    public ResponseEntity<ByteArrayResource> download(@PathVariable long voucherId, @PathVariable String attachmentId) {
        var file = attachments.download(voucherId, attachmentId);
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
        TransactionException.class, IOException.class})
    public ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(1090, "凭证附件结果暂不可核，请使用原请求核实", requestId()));
    }

    private static <T> ResponseEntity<ApiResponse<T>> success(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(result, requestId()));
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
