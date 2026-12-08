package com.fms.tenant;

public record TenantArchiveResponse(
    String fileName,
    String contentType,
    String content,
    String sha256,
    int recordCount
) {}
