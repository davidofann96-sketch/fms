package com.fms.initialbalance;

public record InitialBalanceExportResponse(
    String fileName,
    String contentType,
    String content
) {
}
