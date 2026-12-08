package com.fms.auxiliary;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import jakarta.servlet.http.HttpServletRequest;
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
@RequestMapping("/api/v1/aux-rules/system-presets")
public class AuxiliaryRuleTemplateController {
    private final AuxiliaryRuleTemplateService service;

    public AuxiliaryRuleTemplateController(AuxiliaryRuleTemplateService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<ObjectNode>> list(HttpServletRequest request) {
        requireNoQuery(request);
        return ApiResponse.success(service.list(), requestId());
    }

    @GetMapping("/{templateId}/versions/{versionNo}")
    public ApiResponse<ObjectNode> version(@PathVariable("templateId") String templateId,
        @PathVariable("versionNo") String versionNo, HttpServletRequest request) {
        requireNoQuery(request);
        return ApiResponse.success(service.version(templateId, versionNo), requestId());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<ObjectNode> create(@RequestBody byte[] body, HttpServletRequest request) {
        requireNoQuery(request);
        return ApiResponse.success(service.create(body), requestId());
    }

    @PutMapping(path = "/{templateId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<ObjectNode> update(@PathVariable("templateId") String templateId, @RequestBody byte[] body,
        HttpServletRequest request) {
        requireNoQuery(request);
        return ApiResponse.success(service.update(templateId, body), requestId());
    }

    private static void requireNoQuery(HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw AuxiliaryRuleTemplateService.invalid();
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
