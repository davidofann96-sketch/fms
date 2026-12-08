package com.fms.external;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fms.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.List;
import org.springframework.http.HttpStatus;

public record ExternalApiErrorResponse(
    int code,
    String message,
    @JsonProperty("request_id") String requestId,
    @JsonProperty("source_no") String sourceNo,
    @JsonProperty("source_version") Integer sourceVersion,
    @JsonProperty("field_errors") List<FieldError> fieldErrors,
    boolean retriable,
    @JsonProperty("suggested_action") String suggestedAction
) {
    static final String REQUEST_ID_ATTRIBUTE = ExternalApiErrorResponse.class.getName() + ".requestId";
    static final String SOURCE_NO_ATTRIBUTE = ExternalApiErrorResponse.class.getName() + ".sourceNo";
    static final String SOURCE_VERSION_ATTRIBUTE = ExternalApiErrorResponse.class.getName() + ".sourceVersion";

    public ExternalApiErrorResponse {
        requestId = requestId == null ? "" : requestId;
        sourceNo = sourceNo == null ? "" : sourceNo;
        fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
        suggestedAction = suggestedAction == null ? "" : suggestedAction;
    }

    static ExternalApiErrorResponse from(BusinessException exception, HttpServletRequest request) {
        return from(
            exception,
            attribute(request, REQUEST_ID_ATTRIBUTE, String.class),
            attribute(request, SOURCE_NO_ATTRIBUTE, String.class),
            attribute(request, SOURCE_VERSION_ATTRIBUTE, Integer.class)
        );
    }

    static ExternalApiErrorResponse from(
        BusinessException exception,
        String requestId,
        String sourceNo,
        Integer sourceVersion
    ) {
        return new ExternalApiErrorResponse(
            exception.code(),
            exception.getMessage(),
            requestId,
            sourceNo,
            sourceVersion,
            fieldErrors(exception.getMessage()),
            retriable(exception.status()),
            suggestedAction(exception.status())
        );
    }

    static ExternalApiErrorResponse malformed(String message, HttpServletRequest request) {
        return new ExternalApiErrorResponse(
            5001,
            message,
            attribute(request, REQUEST_ID_ATTRIBUTE, String.class),
            attribute(request, SOURCE_NO_ATTRIBUTE, String.class),
            attribute(request, SOURCE_VERSION_ATTRIBUTE, Integer.class),
            List.of(new FieldError("$", message)),
            false,
            suggestedAction(HttpStatus.BAD_REQUEST)
        );
    }

    static ExternalApiErrorResponse technical(HttpServletRequest request) {
        return new ExternalApiErrorResponse(
            5900,
            "外部接口临时不可用",
            attribute(request, REQUEST_ID_ATTRIBUTE, String.class),
            attribute(request, SOURCE_NO_ATTRIBUTE, String.class),
            attribute(request, SOURCE_VERSION_ATTRIBUTE, Integer.class),
            List.of(),
            true,
            suggestedAction(HttpStatus.SERVICE_UNAVAILABLE)
        );
    }

    static void bind(HttpServletRequest servletRequest, ExternalDocumentRequest request) {
        if (servletRequest == null || request == null) return;
        servletRequest.setAttribute(REQUEST_ID_ATTRIBUTE, request.requestId());
        servletRequest.setAttribute(SOURCE_NO_ATTRIBUTE, request.sourceNo());
        servletRequest.setAttribute(SOURCE_VERSION_ATTRIBUTE, request.sourceVersion());
    }

    static void bind(HttpServletRequest servletRequest, String requestId, String sourceNo, Integer sourceVersion) {
        if (servletRequest == null) return;
        servletRequest.setAttribute(REQUEST_ID_ATTRIBUTE, requestId);
        servletRequest.setAttribute(SOURCE_NO_ATTRIBUTE, sourceNo);
        servletRequest.setAttribute(SOURCE_VERSION_ATTRIBUTE, sourceVersion);
    }

    static boolean retriable(HttpStatus status) {
        return status == HttpStatus.UNPROCESSABLE_ENTITY ||
            status == HttpStatus.TOO_MANY_REQUESTS ||
            status.is5xxServerError();
    }

    static String suggestedAction(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> "修正请求字段后使用新的 request_id 重试";
            case UNAUTHORIZED -> "核对客户端标识、签名、时间戳和随机数";
            case FORBIDDEN -> "联系管理员核对接入状态和权限范围";
            case NOT_FOUND -> "核对来源单号或请求标识";
            case CONFLICT -> "查询当前状态并解决版本或业务冲突";
            case UNPROCESSABLE_ENTITY -> "修复规则或基础资料配置后重处理";
            case TOO_MANY_REQUESTS -> "等待 Retry-After 指定时间后重试";
            default -> status.is5xxServerError()
                ? "稍后使用相同 request_id 重试"
                : "根据错误信息修正后重试";
        };
    }

    static List<FieldError> fieldErrors(String message) {
        if (message == null || message.isBlank()) return List.of();
        return Arrays.stream(new String[] {
            "request_id", "source_no", "source_version", "action", "source", "cancel_reason",
            "doc_type", "biz_date", "amount", "schema_version", "currency", "attachment_ids"
        }).filter(field -> message.startsWith(field + " ") || message.startsWith(field + "仅") || message.startsWith(field + "必"))
            .findFirst()
            .map(field -> List.of(new FieldError(field, message)))
            .orElseGet(List::of);
    }

    private static <T> T attribute(HttpServletRequest request, String name, Class<T> type) {
        if (request == null) return null;
        Object value = request.getAttribute(name);
        return type.isInstance(value) ? type.cast(value) : null;
    }

    public record FieldError(String field, String message) {
    }
}
