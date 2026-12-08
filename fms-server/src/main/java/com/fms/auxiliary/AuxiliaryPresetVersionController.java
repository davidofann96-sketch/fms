package com.fms.auxiliary;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/aux-dim-types/system-presets")
public class AuxiliaryPresetVersionController {
    private final AuxiliaryPresetVersionService service;

    public AuxiliaryPresetVersionController(AuxiliaryPresetVersionService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<AuxiliaryPresetVersionService.Version> get(HttpServletRequest request) {
        requireNoQuery(request);
        return ApiResponse.success(service.get(), requestId());
    }

    @PutMapping(path = "/{dimCode}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AuxiliaryPresetVersionService.Version> update(
        @PathVariable String dimCode, @RequestBody byte[] body, HttpServletRequest request) {
        requireNoQuery(request);
        return ApiResponse.success(service.update(dimCode, body), requestId());
    }

    private static void requireNoQuery(HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) {
            throw new BusinessException(4002, "平台维度预置不接收查询字段", HttpStatus.BAD_REQUEST);
        }
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
