package com.fms.external;

import java.util.List;
import org.springframework.http.HttpStatus;

public record ExternalDocumentBatchItemResponse(
    int index,
    String status,
    boolean success,
    String requestId,
    String sourceNo,
    Integer sourceVersion,
    ExternalDocumentResponse data,
    Integer errorCode,
    String message,
    List<ExternalApiErrorResponse.FieldError> fieldErrors,
    boolean retriable,
    String suggestedAction
) {
    public ExternalDocumentBatchItemResponse {
        requestId = requestId == null ? "" : requestId;
        sourceNo = sourceNo == null ? "" : sourceNo;
        fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
        suggestedAction = suggestedAction == null ? "" : suggestedAction;
    }

    static ExternalDocumentBatchItemResponse success(
        int index,
        ExternalDocumentRequest request,
        ExternalDocumentResponse data
    ) {
        return new ExternalDocumentBatchItemResponse(
            index, "SUCCESS", true, request.requestId(), request.sourceNo(), request.sourceVersion(),
            data, null, "success", List.of(), false, ""
        );
    }

    static ExternalDocumentBatchItemResponse failure(
        int index,
        ExternalDocumentRequest request,
        com.fms.common.exception.BusinessException exception
    ) {
        return new ExternalDocumentBatchItemResponse(
            index, "FAILED", false,
            request == null ? "" : request.requestId(),
            request == null ? "" : request.sourceNo(),
            request == null ? null : request.sourceVersion(),
            null, exception.code(), exception.getMessage(),
            ExternalApiErrorResponse.fieldErrors(exception.getMessage()),
            ExternalApiErrorResponse.retriable(exception.status()),
            ExternalApiErrorResponse.suggestedAction(exception.status())
        );
    }

    static ExternalDocumentBatchItemResponse technicalFailure(
        int index,
        ExternalDocumentRequest request
    ) {
        return new ExternalDocumentBatchItemResponse(
            index, "FAILED", false,
            request == null ? "" : request.requestId(),
            request == null ? "" : request.sourceNo(),
            request == null ? null : request.sourceVersion(),
            null, 5900, "外部接口临时不可用", List.of(), true,
            ExternalApiErrorResponse.suggestedAction(HttpStatus.SERVICE_UNAVAILABLE)
        );
    }
}
