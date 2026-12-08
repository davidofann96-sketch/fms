package com.fms.asset;

import java.time.LocalDateTime;

public record AssetAttachment(
    long attachmentId,
    long assetId,
    String tenantCode,
    String fileName,
    String storageKey,
    String contentType,
    long fileSize,
    LocalDateTime createdAt
) {
}
