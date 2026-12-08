package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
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
@RequestMapping("/api/v1/external/document-types")
public class ExternalDocumentTypeController {
    private final ExternalRuleConfigurationService service;

    ExternalDocumentTypeController(ExternalRuleConfigurationService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<ExternalDocumentTypeService.DocumentTypeOption>> list() {
        return ApiResponse.success(service.documentTypes(), requestId());
    }

    @PostMapping
    public ApiResponse<ExternalDocumentTypeService.DocumentTypeOption> create(
        @RequestBody ExternalDocumentTypeCommand command
    ) {
        return ApiResponse.success(service.createDocumentType(command), requestId());
    }

    @GetMapping("/{code}/{schemaVersion}")
    public ApiResponse<ExternalDocumentTypeService.DocumentTypeOption> detail(
        @PathVariable String code, @PathVariable int schemaVersion
    ) {
        return ApiResponse.success(service.documentTypeDetail(code, schemaVersion), requestId());
    }

    @PutMapping("/{code}/{schemaVersion}")
    public ApiResponse<ExternalDocumentTypeService.DocumentTypeOption> updateDraft(
        @PathVariable String code,
        @PathVariable int schemaVersion,
        @RequestBody ExternalDocumentTypeCommand command
    ) {
        return ApiResponse.success(service.updateDocumentType(code, schemaVersion, command), requestId());
    }

    @PostMapping("/{code}/{schemaVersion}/publish")
    public ApiResponse<ExternalDocumentTypeService.DocumentTypeOption> publish(
        @PathVariable String code, @PathVariable int schemaVersion
    ) {
        return ApiResponse.success(service.publishDocumentType(code, schemaVersion), requestId());
    }

    @PostMapping("/{code}/{schemaVersion}/copy")
    public ApiResponse<ExternalDocumentTypeService.DocumentTypeOption> copy(
        @PathVariable String code, @PathVariable int schemaVersion
    ) {
        return ApiResponse.success(service.copyDocumentType(code, schemaVersion), requestId());
    }

    @PostMapping("/{code}/{schemaVersion}/retire")
    public ApiResponse<ExternalDocumentTypeService.DocumentTypeOption> retire(
        @PathVariable String code, @PathVariable int schemaVersion
    ) {
        return ApiResponse.success(service.retireDocumentType(code, schemaVersion), requestId());
    }

    @DeleteMapping("/{code}/{schemaVersion}")
    public ApiResponse<Void> deleteDraft(
        @PathVariable String code, @PathVariable int schemaVersion
    ) {
        service.deleteDocumentTypeDraft(code, schemaVersion);
        return ApiResponse.success(null, requestId());
    }

    @GetMapping("/{code}/{schemaVersion}/references")
    public ApiResponse<List<ExternalDocumentTypeService.DocumentTypeReference>> references(
        @PathVariable String code, @PathVariable int schemaVersion
    ) {
        return ApiResponse.success(service.documentTypeReferences(code, schemaVersion), requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
