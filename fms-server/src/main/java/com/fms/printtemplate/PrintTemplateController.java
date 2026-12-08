package com.fms.printtemplate;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/print-templates")
public class PrintTemplateController {
    private static final MediaType TRUE_TYPE_FONT = new MediaType("font", "ttf");
    private final PrintTemplateService service;
    private final PermissionService permissionService;
    private final PlatformPrintTemplateService platform;
    private final PrintTemplateDesignFontAccess designFontAccess;

    public PrintTemplateController(PrintTemplateService service, PermissionService permissionService) {
        this(service, permissionService, null);
    }

    public PrintTemplateController(PrintTemplateService service, PermissionService permissionService,
        PlatformPrintTemplateService platform) {
        this(service, permissionService, platform, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public PrintTemplateController(PrintTemplateService service, PermissionService permissionService,
        PlatformPrintTemplateService platform, PrintTemplateDesignFontAccess designFontAccess) {
        this.service = service;
        this.permissionService = permissionService;
        this.platform = platform;
        this.designFontAccess = designFontAccess;
    }

    @GetMapping
    public ApiResponse<List<PrintTemplateListResponse>> list(@RequestParam String tenantCode) {
        if (platformDomain(tenantCode)) return ApiResponse.success(platform.list(), requestId());
        permissionService.requireCurrentHomeAction("print_template:view", tenantCode);
        return ApiResponse.success(service.list(tenantCode), requestId());
    }

    @GetMapping("/design-resources/font")
    public ResponseEntity<InputStreamResource> designFont(@RequestParam String tenantCode) {
        if (platformDomain(tenantCode)) {
            designFontAccess.requirePlatformManager();
        } else {
            designFontAccess.requireEnterpriseManager(tenantCode);
        }
        var font = StandardPrintTemplates.openDesignFont();
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .contentType(TRUE_TYPE_FONT)
            .contentLength(font.available())
            .body(new InputStreamResource(font));
    }

    @GetMapping("/{identifier}")
    public ApiResponse<PrintTemplateListResponse> detail(@PathVariable String identifier,
        @RequestParam String tenantCode, @RequestParam(defaultValue="CODE") String identityKind) {
        return ApiResponse.success(platformDomain(tenantCode) ? platform.detail(identifier, identityKind)
            : service.detail(tenantCode, identifier, identityKind), requestId());
    }

    @GetMapping("/{templateId}/versions")
    public ApiResponse<PrintTemplateVersionRow.Page> versions(@PathVariable String templateId,
        @RequestParam String tenantCode, @RequestParam int page, @RequestParam int pageSize) {
        return ApiResponse.success(platformDomain(tenantCode) ? platform.versions(templateId, page, pageSize)
            : service.versions(tenantCode, templateId, page, pageSize), requestId());
    }

    @GetMapping("/{templateId}/versions/{versionId}")
    public ApiResponse<PrintTemplateVersionRow.Detail> version(@PathVariable String templateId,
        @PathVariable String versionId, @RequestParam String tenantCode) {
        return ApiResponse.success(platformDomain(tenantCode) ? platform.version(templateId, versionId)
            : service.version(tenantCode, templateId, versionId), requestId());
    }

    @PostMapping
    public ApiResponse<PrintTemplateListResponse> create(@RequestParam String tenantCode,
        @RequestBody com.fasterxml.jackson.databind.JsonNode body) {
        permissionService.requireCurrentHomeAction("print_template:manage", tenantCode);
        return ApiResponse.success(service.create(tenantCode, PrintTemplateCreateRequest.from(body)), requestId());
    }

    private static boolean platformDomain(String tenantCode) {
        return "SYSTEM".equals(tenantCode) || "system".equals(tenantCode);
    }

    @PostMapping("/system-presets/initialize")
    public ApiResponse<List<PrintTemplateListResponse>> initializeSystemPresets(
        @RequestBody(required=false) byte[] body) {
        if (body != null && body.length != 0) throw PrintTemplateCreateRequest.invalid();
        return ApiResponse.success(platform.initialize(), requestId());
    }

    @PostMapping("/{templateCode}/copy")
    public ApiResponse<PrintTemplateResponse> copy(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        permissionService.requireCurrentHomeAction("print_template:manage", tenantCode);
        return ApiResponse.success(service.copySystemTemplate(tenantCode, templateCode), requestId());
    }

    @PutMapping("/{templateCode}")
    public ApiResponse<?> update(
        @PathVariable String templateCode,
        @RequestParam String tenantCode,
        @RequestParam(required=false) String identityKind,
        @RequestBody com.fasterxml.jackson.databind.JsonNode body
    ) {
        if ("ID".equals(identityKind)) {
            var layout = PrintLayoutRequest.from(body);
            if (platformDomain(tenantCode))
                return ApiResponse.success(platform.saveLayout(templateCode, layout), requestId());
            permissionService.requireCurrentHomeAction("print_template:manage", tenantCode);
            return ApiResponse.success(service.saveLayout(tenantCode, templateCode, layout), requestId());
        }
        if (identityKind != null && !"CODE".equals(identityKind) || body != null && body.has("layoutJson"))
            throw new com.fms.common.exception.BusinessException(90160004, "模板标识种类和请求字段不匹配",
                org.springframework.http.HttpStatus.BAD_REQUEST);
        PrintTemplateUpdateRequest request = PrintTemplateUpdateRequest.from(body);
        if (platformDomain(tenantCode))
            return ApiResponse.success(platform.update(templateCode, identityKind, request), requestId());
        permissionService.requireCurrentHomeAction("print_template:manage", tenantCode);
        return ApiResponse.success(identityKind == null ? service.update(tenantCode, templateCode, request)
            : service.update(tenantCode, templateCode, identityKind, request), requestId());
    }

    @DeleteMapping("/{templateCode}")
    public ApiResponse<Void> delete(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        if (platformDomain(tenantCode)) {
            platform.delete(templateCode);
            return ApiResponse.success(null, requestId());
        }
        permissionService.requireCurrentHomeAction("print_template:manage", tenantCode);
        service.delete(tenantCode, templateCode);
        return ApiResponse.success(null, requestId());
    }

    @PutMapping("/{templateCode}/enable")
    public ApiResponse<PrintTemplateResponse> enable(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        permissionService.requireCurrentHomeAction("print_template:manage", tenantCode);
        return ApiResponse.success(service.enable(tenantCode, templateCode), requestId());
    }

    @PutMapping("/{templateCode}/disable")
    public ApiResponse<PrintTemplateResponse> disable(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        permissionService.requireCurrentHomeAction("print_template:manage", tenantCode);
        return ApiResponse.success(service.disable(tenantCode, templateCode), requestId());
    }

    @PutMapping("/{templateCode}/default")
    public ApiResponse<PrintTemplateResponse> setDefault(
        @PathVariable String templateCode,
        @RequestParam String tenantCode
    ) {
        permissionService.requireCurrentHomeAction("print_template:manage", tenantCode);
        return ApiResponse.success(service.setDefault(tenantCode, templateCode), requestId());
    }

    @PostMapping("/preview")
    public ApiResponse<PrintTemplatePreviewResponse> preview(@Valid @RequestBody PrintTemplatePreviewRequest request) {
        permissionService.requireCurrentHomeAction("print_template:use", request.tenantCode());
        return ApiResponse.success(service.preview(request), requestId());
    }

    private String requestId() {
        return RequestContextHolder.get().requestId();
    }
}
