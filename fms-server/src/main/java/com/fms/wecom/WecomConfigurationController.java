package com.fms.wecom;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wecom/config")
public final class WecomConfigurationController {
    private final WecomConfigurationService service;
    public WecomConfigurationController(WecomConfigurationService service) {this.service=service;}

    @GetMapping public ApiResponse<WecomConfigResponse> read() {return ApiResponse.success(service.read(),requestId());}
    @PutMapping public ApiResponse<WecomConfigResponse> save(@Valid @RequestBody WecomConfigRequest request) {
        return ApiResponse.success(service.save(request),requestId());
    }
    @PostMapping("/test") public ApiResponse<WecomConfigTestResponse> testConnection(@Valid @RequestBody WecomConfigRequest request) {
        return ApiResponse.success(service.testConnection(request),requestId());
    }

    /** 保留公共错误壳；不将提交未知说成失败，也不记录可能含材料的原异常或请求。 */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ApiResponse<Void>> error(RuntimeException exception) {
        if(exception instanceof WecomConfigurationFailure classified)
            return ResponseEntity.status(classified.status()).body(ApiResponse.failure(classified.code(),classified.getMessage(),requestId()));
        if(exception instanceof BusinessException business)
            return ResponseEntity.status(business.status()).body(ApiResponse.failure(business.code(),business.getMessage(),requestId()));
        if(exception instanceof HttpMessageNotReadableException)
            return ResponseEntity.badRequest().body(ApiResponse.failure(4002,"请求参数不合法",requestId()));
        if(exception instanceof IllegalArgumentException)
            return ResponseEntity.badRequest().body(ApiResponse.failure(4001,"企微配置请求参数不合法",requestId()));
        return ResponseEntity.internalServerError().body(ApiResponse.failure(9001,"企微配置处理未确认完成，请重新读取后核实",requestId()));
    }
    private String requestId() {return RequestContextHolder.get()==null?"":RequestContextHolder.get().requestId();}
}
