package com.fms.external;

import java.util.List;

public record ExternalDocumentBatchResponse(
    String batchStatus,
    int successCount,
    int failureCount,
    List<ExternalDocumentBatchItemResponse> results
) {
    public ExternalDocumentBatchResponse {
        results = results == null ? List.of() : List.copyOf(results);
    }

    static ExternalDocumentBatchResponse of(
        int successCount,
        List<ExternalDocumentBatchItemResponse> results
    ) {
        int failureCount = results.size() - successCount;
        String status = failureCount == 0 ? "SUCCESS" : successCount == 0 ? "FAILED" : "PARTIAL";
        return new ExternalDocumentBatchResponse(status, successCount, failureCount, results);
    }
}
