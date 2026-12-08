package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/external/credentials")
public class ExternalCredentialController {
    private final ExternalCredentialService credentialService;

    public ExternalCredentialController(ExternalCredentialService credentialService) {
        this.credentialService = credentialService;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<ExternalCredentialCreatedResponse>> create(
        @Valid @RequestBody ExternalCredentialCreateRequest request
    ) {
        return oneTime(ApiResponse.success(credentialService.create(request), requestId()));
    }

    @GetMapping
    public ApiResponse<List<ExternalCredentialResponse>> list() {
        return ApiResponse.success(credentialService.list(), requestId());
    }

    @PutMapping("/{credentialId}/enabled")
    public ApiResponse<ExternalCredentialResponse> setEnabled(
        @PathVariable long credentialId, @RequestBody ExternalCredentialEnabledRequest request
    ) {
        return ApiResponse.success(credentialService.setEnabled(credentialId, request.enabled()), requestId());
    }

    @PutMapping("/{credentialId}/query-enabled")
    public ApiResponse<ExternalCredentialResponse> setQueryEnabled(
        @PathVariable long credentialId, @RequestBody ExternalCredentialQueryPermissionRequest request
    ) {
        return ApiResponse.success(credentialService.setAllowQuery(credentialId, request.allowQuery()), requestId());
    }

    @PutMapping("/{credentialId}")
    public ApiResponse<ExternalCredentialResponse> updateMetadata(
        @PathVariable long credentialId, @Valid @RequestBody ExternalCredentialUpdateRequest request
    ) {
        return ApiResponse.success(credentialService.updateMetadata(credentialId, request), requestId());
    }

    @PostMapping("/{credentialId}/regenerate")
    public ResponseEntity<ApiResponse<ExternalCredentialCreatedResponse>> regenerate(@PathVariable long credentialId) {
        return oneTime(ApiResponse.success(credentialService.regenerate(credentialId), requestId()));
    }

    @PostMapping("/{credentialId}/emergency-regenerate")
    public ResponseEntity<ApiResponse<ExternalCredentialCreatedResponse>> emergencyRegenerate(
        @PathVariable long credentialId
    ) {
        return oneTime(ApiResponse.success(credentialService.emergencyRegenerate(credentialId), requestId()));
    }

    private <T> ResponseEntity<ApiResponse<T>> oneTime(ApiResponse<T> body) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.PRAGMA, "no-cache")
            .header(HttpHeaders.EXPIRES, "0")
            .body(body);
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
