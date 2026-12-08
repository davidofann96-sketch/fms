package com.fms.businessvoucher;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/voucher-templates/business-generation")
public class FormalVoucherTemplateController {
    private final FormalVoucherTemplateService service;

    public FormalVoucherTemplateController(FormalVoucherTemplateService service) {
        this.service = service;
    }

    @GetMapping("/presets")
    public ApiResponse<List<FormalVoucherPresetService.Preset>> presets() {
        return ApiResponse.success(service.selectablePresets(), requestId());
    }

    @PostMapping(path = "/adopt", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<FormalVoucherTemplateService.Result> adopt(@RequestBody byte[] body) {
        return ApiResponse.success(service.adopt(body), requestId());
    }

    @GetMapping
    public ApiResponse<List<FormalVoucherTemplateService.View>> list() {
        return ApiResponse.success(service.list(), requestId());
    }

    @GetMapping("/{templateId}/versions/{versionNo}")
    public ApiResponse<FormalVoucherTemplateService.View> version(@PathVariable("templateId") String templateId,
        @PathVariable("versionNo") String versionNo) {
        return ApiResponse.success(service.version(templateId, versionNo), requestId());
    }

    @PutMapping(path = "/{templateId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<FormalVoucherTemplateService.Result> update(@PathVariable("templateId") String templateId,
        @RequestBody byte[] body) {
        return ApiResponse.success(service.update(templateId, body), requestId());
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? null : context.requestId();
    }
}
