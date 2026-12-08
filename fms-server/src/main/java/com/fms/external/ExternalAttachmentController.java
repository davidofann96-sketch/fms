package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/external/v1/attachments")
class ExternalAttachmentController {
    private final ExternalAttachmentService service;

    ExternalAttachmentController(ExternalAttachmentService service) {
        this.service = service;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ApiResponse<ExternalAttachmentResponse> upload(@RequestParam("file") MultipartFile file) throws IOException {
        ExternalApiPrincipal principal = principal();
        ExternalAttachmentRecord uploaded = service.upload(
            principal.tenantCode(), principal.source(), file.getOriginalFilename(),
            file.getContentType(), file.getBytes()
        );
        try {
            return ApiResponse.success(ExternalAttachmentResponse.from(service.scan(uploaded.attachmentId())), requestId());
        } catch (IllegalStateException exception) {
            throw new BusinessException(4860, "附件扫描服务不可用或附件被隔离", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    @GetMapping({"/{attachmentId}", "/{attachmentId}/status"})
    ApiResponse<ExternalAttachmentResponse> detail(@PathVariable String attachmentId) {
        ExternalApiPrincipal principal = principal();
        return ApiResponse.success(ExternalAttachmentResponse.from(
            service.detail(attachmentId, principal.tenantCode(), principal.source())
        ), requestId());
    }

    @GetMapping("/{attachmentId}/download")
    ResponseEntity<ByteArrayResource> download(@PathVariable String attachmentId) {
        ExternalApiPrincipal principal = principal();
        ExternalAttachmentService.DownloadFile file = service.downloadFile(
            attachmentId, principal.tenantCode(), principal.source()
        );
        byte[] content = file.content();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType(file.contentType()))
            .contentLength(content.length)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(file.originalName(), StandardCharsets.UTF_8).build().toString())
            .body(new ByteArrayResource(content));
    }

    private ExternalApiPrincipal principal() {
        Authentication authentication = org.springframework.security.core.context.SecurityContextHolder
            .getContext().getAuthentication();
        Object value = authentication == null ? null : authentication.getPrincipal();
        if (value instanceof ExternalApiPrincipal principal) {
            return principal;
        }
        throw new BusinessException(4801, "外部接口鉴权失败", HttpStatus.UNAUTHORIZED);
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
