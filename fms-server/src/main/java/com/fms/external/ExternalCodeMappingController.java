package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/external/code-mappings")
public class ExternalCodeMappingController {
    private final ExternalCodeMappingService service;
    public ExternalCodeMappingController(ExternalCodeMappingService service) { this.service = service; }
    @PostMapping public ApiResponse<MappingResponse> create(@RequestBody ExternalCodeMappingCommand command) {
        return ApiResponse.success(MappingResponse.from(service.create(command)), requestId());
    }
    @GetMapping public ApiResponse<List<MappingResponse>> list() {
        return ApiResponse.success(service.list().stream().map(MappingResponse::from).toList(), requestId());
    }
    @GetMapping("/sources") public ApiResponse<List<ExternalCodeMappingSourceOption>> sources() { return ApiResponse.success(service.sourceOptions(), requestId()); }
    @GetMapping("/{mappingId}") public ApiResponse<MappingResponse> detail(@PathVariable long mappingId) {
        return ApiResponse.success(MappingResponse.from(service.detail(mappingId)), requestId());
    }
    @GetMapping("/{mappingId}/references") public ApiResponse<List<ExternalCodeMappingReference>> references(@PathVariable long mappingId) { return ApiResponse.success(service.references(mappingId), requestId()); }
    @PutMapping("/{mappingId}") public ApiResponse<MappingResponse> update(@PathVariable long mappingId,
            @RequestBody ExternalCodeMappingCommand command) {
        return ApiResponse.success(MappingResponse.from(service.update(mappingId, command)), requestId());
    }
    @PostMapping("/{mappingId}/confirm") public ApiResponse<MappingResponse> confirm(@PathVariable long mappingId) {
        return ApiResponse.success(MappingResponse.from(service.confirm(mappingId)), requestId());
    }
    @PostMapping("/{mappingId}/retire") public ApiResponse<MappingResponse> retire(@PathVariable long mappingId) {
        return ApiResponse.success(MappingResponse.from(service.retire(mappingId)), requestId());
    }
    @DeleteMapping("/{mappingId}") public ApiResponse<Void> delete(@PathVariable long mappingId) { service.delete(mappingId); return ApiResponse.success(null, requestId()); }
    private String requestId() { return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId(); }

    public record MappingResponse(long mappingId, String tenantCode, String source, String dimensionType,
            String externalCode, String externalName, String targetValueId, LocalDateTime updatedAt, String matchMethod,
            LocalDateTime createdAt, String status, int referenceCount, String suggestionReason, String confirmedBy,
            LocalDateTime confirmedAt) {
        private static MappingResponse from(ExternalCodeMapping row) {
            return new MappingResponse(row.mappingId(), row.tenantCode(), row.source(), row.dimensionType(),
                row.externalCode(), row.externalName(), Long.toString(row.targetValueId()), row.updatedAt(), row.matchMethod(),
                row.createdAt(), row.status(), row.referenceCount(), row.suggestionReason(), row.confirmedBy(), row.confirmedAt());
        }
    }
}
