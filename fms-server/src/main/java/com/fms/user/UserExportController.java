package com.fms.user;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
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
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/v1/users/exports")
public class UserExportController {
    private final UserExportService exports;

    public UserExportController(UserExportService exports) {
        this.exports = exports;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<UserExportService.ExportResult>> publish(@Valid @RequestBody UserExportRequest request) {
        var result = exports.create(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(result, requestId()));
    }

    @GetMapping("/{fileRef}/download")
    public ResponseEntity<ByteArrayResource> download(@PathVariable UUID fileRef) {
        var file = exports.download(fileRef);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType(file.contentType())).contentLength(file.body().length)
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options", "nosniff")
            .body(new ByteArrayResource(file.body()));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> exportFailure(BusinessException failure) {
        return ResponseEntity.status(failure.status()).cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(failure.code(), failure.getMessage(), requestId()));
    }

    @ExceptionHandler({PersistenceException.class, DataAccessException.class, TransactionException.class,
        IllegalStateException.class})
    public ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(9001, "导出结果暂不可核，请使用原请求重试", requestId()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> invalidReference() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(4002, "请求参数不合法", requestId()));
    }

    private String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
