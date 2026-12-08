package com.fms.printtemplate;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartHttpServletRequest;

@RestController
@RequestMapping("/api/v1/print-templates/{templateId}/image-resources")
public class PrintTemplateImageController {
    private final PrintTemplateService templates;
    private final PermissionService permissions;

    public PrintTemplateImageController(PrintTemplateService templates, PermissionService permissions) {
        this.templates = templates;
        this.permissions = permissions;
    }

    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<PrintTemplateImage> upload(@PathVariable String templateId,
        @RequestParam String tenantCode, MultipartHttpServletRequest request) {
        permissions.requireCurrentHomeAction("print_template:view", tenantCode);
        permissions.requireCurrentHomeAction("print_template:manage", tenantCode);
        var parts = request.getMultiFileMap();
        var files = parts.get("file");
        if (parts.size() != 1 || files == null || files.size() != 1) throw PrintTemplateImage.invalid();
        var upload = PrintTemplateImageStore.decode(files.get(0));
        return ApiResponse.success(templates.uploadImage(tenantCode, templateId, upload), RequestContextHolder.get().requestId());
    }

    @GetMapping("/{resourceId}/content")
    public ResponseEntity<byte[]> content(@PathVariable String templateId, @PathVariable String resourceId,
        @RequestParam String tenantCode, @RequestParam(required=false) String versionId) {
        var image = templates.readImage(tenantCode, templateId, resourceId, versionId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .contentType(MediaType.parseMediaType(image.mediaType())).contentLength(image.data().length).body(image.data());
    }
}
