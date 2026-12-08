package com.fms.common.web;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.subject.SubjectYearVersionMissingException;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusinessException(BusinessException exception) {
        return ResponseEntity.status(exception.status())
            .body(ApiResponse.failure(exception.code(), exception.getMessage(), requestId()));
    }

    /** 保留原数字响应字段，通过业务原因承接04在多个模块共用的确切缺年版口径。 */
    @ExceptionHandler(SubjectYearVersionMissingException.class)
    public ResponseEntity<ApiResponse<Map<String, Object>>> handleSubjectYearVersionMissing(
        SubjectYearVersionMissingException exception) {
        Map<String, Object> details = Map.of("reason", SubjectYearVersionMissingException.REASON, "year", exception.year());
        return ResponseEntity.status(exception.status())
            .body(new ApiResponse<>(exception.code(), exception.getMessage(), details, requestId()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgumentException(IllegalArgumentException exception) {
        return ResponseEntity.badRequest()
            .body(ApiResponse.failure(4001, exception.getMessage(), requestId()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationException(MethodArgumentNotValidException exception) {
        return ResponseEntity.badRequest()
            .body(ApiResponse.failure(4002, "请求参数不合法", requestId()));
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableMessage(
        org.springframework.http.converter.HttpMessageNotReadableException exception
    ) {
        return ResponseEntity.badRequest().body(ApiResponse.failure(4002, "请求参数不合法", requestId()));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(
        HttpRequestMethodNotSupportedException exception
    ) {
        HttpHeaders headers = new HttpHeaders();
        Set<HttpMethod> supportedMethods = exception.getSupportedHttpMethods();
        if (supportedMethods != null && !supportedMethods.isEmpty()) {
            headers.setAllow(supportedMethods);
        }
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
            .headers(headers)
            .body(ApiResponse.failure(4050, "请求方法不支持", requestId()));
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public ApiResponse<Void> handleException(Exception exception) {
        log.error("Unhandled request exception, requestId={}", requestId(), exception);
        return ApiResponse.failure(9001, "服务异常", requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
