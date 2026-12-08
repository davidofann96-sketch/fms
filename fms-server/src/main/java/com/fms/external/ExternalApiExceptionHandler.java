package com.fms.external;

import com.fms.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {
    ExternalDocumentController.class,
    ExternalAttachmentController.class,
    ExternalReportController.class,
    ExternalHealthController.class
})
public class ExternalApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ExternalApiExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ExternalApiErrorResponse> handleBusiness(
        BusinessException exception,
        HttpServletRequest request
    ) {
        HttpHeaders headers = noStoreHeaders();
        if (exception.status() == HttpStatus.TOO_MANY_REQUESTS) {
            headers.set("Retry-After", "60");
        }
        return new ResponseEntity<>(ExternalApiErrorResponse.from(exception, request), headers, exception.status());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class})
    public ResponseEntity<ExternalApiErrorResponse> handleMalformed(
        Exception exception,
        HttpServletRequest request
    ) {
        return new ResponseEntity<>(
            ExternalApiErrorResponse.malformed("请求结构或字段格式不合法", request),
            noStoreHeaders(),
            HttpStatus.BAD_REQUEST
        );
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<ExternalApiErrorResponse> handleForbidden(
        SecurityException exception,
        HttpServletRequest request
    ) {
        return handleBusiness(
            new BusinessException(4810, "外部接口权限范围不足", HttpStatus.FORBIDDEN),
            request
        );
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ExternalApiErrorResponse> handleTechnical(
        Exception exception,
        HttpServletRequest request
    ) {
        log.error("External API failed, exceptionType={}", exception.getClass().getName());
        return new ResponseEntity<>(
            ExternalApiErrorResponse.technical(request),
            noStoreHeaders(),
            HttpStatus.INTERNAL_SERVER_ERROR
        );
    }

    private HttpHeaders noStoreHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.CACHE_CONTROL, "no-store");
        headers.set(HttpHeaders.PRAGMA, "no-cache");
        headers.set(HttpHeaders.EXPIRES, "0");
        return headers;
    }
}
