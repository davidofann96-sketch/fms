package com.fms.asset;

import java.math.BigDecimal;

record AssetAttachmentPersistenceRow(Long id, Long assetId, String fileName, String storageKey,
    String contentType, Long fileSize, String createdAt) {
    static AssetAttachmentPersistenceRow from(AssetAttachment value) {
        if (value == null) throw new IllegalArgumentException("资产附件不能为空");
        if (value.attachmentId() != 0) AssetStateRowValues.positiveId(value.attachmentId(), "附件ID", false);
        AssetStateRowValues.positiveId(value.assetId(), "资产ID", false);
        AssetStateRowValues.text(value.fileName(), "附件文件名", true);
        AssetStateRowValues.text(value.storageKey(), "附件存储键", true);
        AssetStateRowValues.text(value.contentType(), "附件类型", true);
        return new AssetAttachmentPersistenceRow(value.attachmentId() == 0 ? null : value.attachmentId(),
            value.assetId(), value.fileName(), value.storageKey(), value.contentType(), value.fileSize(),
            AssetStateRowValues.encodeTime(value.createdAt()));
    }

    AssetAttachmentPersistenceRow withId(long nextId) {
        AssetStateRowValues.positiveId(nextId, "附件ID", false);
        return new AssetAttachmentPersistenceRow(nextId, assetId, fileName, storageKey, contentType,
            fileSize, createdAt);
    }

    AssetAttachment toAttachment(String trustedTenantCode) {
        AssetStateRowValues.positiveId(id, "附件ID", false);
        AssetStateRowValues.positiveId(assetId, "资产ID", false);
        AssetStateRowValues.nonBlank(trustedTenantCode, "可信企业编码");
        if (fileSize == null || fileSize < 0) throw new IllegalArgumentException("附件大小非法");
        return new AssetAttachment(id, assetId, trustedTenantCode, fileName, storageKey, contentType,
            fileSize, AssetStateRowValues.time(createdAt));
    }
}
