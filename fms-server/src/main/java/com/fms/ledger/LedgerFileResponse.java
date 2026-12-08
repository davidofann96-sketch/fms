package com.fms.ledger;

public record LedgerFileResponse(
    String fileName,
    String contentType,
    String content
) {
}
