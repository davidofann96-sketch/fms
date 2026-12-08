package com.fms.auxiliary;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import java.util.Locale;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/aux-dim-values")
public class AuxiliaryValueController {
    private final AuxiliaryService service;
    private final PermissionService permissionService;

    public AuxiliaryValueController(AuxiliaryService service, PermissionService permissionService) {
        this.service = service;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<AuxiliaryValueListResponse> list(@RequestParam String tenantCode, @RequestParam String dimCode,
        @RequestParam(required = false) String nameKeyword, @RequestParam(required = false) String codeKeyword,
        @RequestParam(required = false) String status, @RequestParam(required = false) String parentGroupId,
        @RequestParam(required = false) Integer page,
        @RequestParam(required = false) Integer pageSize) {
        permissionService.require("auxiliary_value:view");
        Long groupId;
        try {
            groupId = parentGroupId == null ? null : AuxiliaryValueParentGroup.parseId(parentGroupId);
        } catch (NumberFormatException invalid) {
            throw new BusinessException(400101, "上级分组ID无效", HttpStatus.BAD_REQUEST);
        }
        return ApiResponse.success(service.listValues(tenantCode, dimCode, nameKeyword, codeKeyword, status, groupId,
            page, pageSize), requestId());
    }

    @GetMapping("/{id}")
    public ApiResponse<AuxiliaryValueResponse> detail(@PathVariable long id, @RequestParam String tenantCode,
        @RequestParam String dimCode) {
        permissionService.require("auxiliary_value:view");
        return ApiResponse.success(service.getValue(tenantCode, dimCode, id), requestId());
    }

    @GetMapping("/{id}/usage")
    public ApiResponse<AuxiliaryService.ValueUsage> usage(@PathVariable long id, @RequestParam String tenantCode,
        @RequestParam String dimCode) {
        permissionService.require("auxiliary:usage_view");
        return ApiResponse.success(service.getValueUsage(tenantCode, dimCode, id), requestId());
    }

    @PostMapping
    public ApiResponse<AuxiliaryValueResponse> create(@Valid @RequestBody AuxiliaryValueCreateRequest request) {
        permissionService.require("auxiliary_value:create");
        return ApiResponse.success(
            service.createValue(
                request.tenantCode(),
                request.dimCode(),
                request.valueCode(),
                request.valueName(),
                request.groupName(),
                request.parentGroupId(),
                request.projectParentValueId(),
                request.remark()
            ),
            requestId()
        );
    }

    @PutMapping("/{id}")
    public ApiResponse<AuxiliaryValueResponse> update(
        @PathVariable long id,
        @Valid @RequestBody AuxiliaryValueUpdateRequest request
    ) {
        permissionService.require("auxiliary_value:edit");
        return ApiResponse.success(
            service.updateValue(request.tenantCode(), id, request.valueName(), request.expectedValueName(),
                request.groupName(), request.parentGroupId(), request.projectParentValueId(), request.remark()),
            requestId()
        );
    }

    @PutMapping({"/batch-status", "/status"})
    public ApiResponse<java.util.List<AuxiliaryValueResponse>> updateStatus(
        @Valid @RequestBody AuxiliaryValueStatusRequest request
    ) {
        permissionService.require("auxiliary_value:status");
        return ApiResponse.success(service.updateValueStatus(request.tenantCode(), request.ids(), request.enabled()), requestId());
    }

    @GetMapping("/template")
    public ApiResponse<AuxiliaryValueExportResponse> template(
        @RequestParam String dimCode,
        @RequestParam String format
    ) {
        permissionService.require("auxiliary_value:export");
        return ApiResponse.success(service.valueTemplate(dimCode, format), requestId());
    }

    @GetMapping("/export")
    public ApiResponse<AuxiliaryValueExportResponse> export(
        @RequestParam String tenantCode,
        @RequestParam String dimCode,
        @RequestParam String format
    ) {
        permissionService.require("auxiliary_value:export");
        return ApiResponse.success(service.exportValues(tenantCode, dimCode, format), requestId());
    }

    @PostMapping("/export")
    public ApiResponse<AuxiliaryValueExportResponse> export(@RequestBody String body) {
        permissionService.require("auxiliary_value:export");
        return ApiResponse.success(service.exportValues(AuxiliaryValueExportRequest.parse(body)), requestId());
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<AuxiliaryValueImportResult> importValues(
        @RequestParam String tenantCode,
        @RequestParam String dimCode,
        @RequestParam("operationId") String operationId,
        @RequestParam MultipartFile file
    ) throws java.io.IOException {
        permissionService.require("auxiliary_value:import");
        String fileName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        String format = fileName.endsWith(".xlsx") ? "XLSX" : fileName.endsWith(".csv") ? "CSV" : "UNSUPPORTED";
        return ApiResponse.success(service.importValues(tenantCode, dimCode, file.getBytes(), format, operationId), requestId());
    }

    @GetMapping("/import-result")
    public ApiResponse<AuxiliaryValueImportResult> importResult(@RequestParam("tenantCode") String tenantCode,
        @RequestParam("dimCode") String dimCode, @RequestParam("operationId") String operationId) {
        permissionService.require("auxiliary_value:import");
        return ApiResponse.success(service.valueImportResult(tenantCode, dimCode, operationId), requestId());
    }

    @GetMapping("/{id}/deletion-check")
    public ApiResponse<Void> checkDeletion(@PathVariable long id, @RequestParam String tenantCode) {
        permissionService.require("auxiliary_value:delete");
        service.checkValueDeletion(tenantCode, id);
        return ApiResponse.success(null, requestId());
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id, @RequestParam String tenantCode) {
        permissionService.require("auxiliary_value:delete");
        service.deleteValue(tenantCode, id);
        return ApiResponse.success(null, requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
