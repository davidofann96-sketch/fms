package com.fms.printtemplate;

import java.util.HexFormat;
import java.util.List;

record PrintTemplateVersionRow(Long templateId, Long versionId, Long versionNo, String schemaVersion,
    String componentsJson, String layoutJson, byte[] semanticSha256, byte[] fieldCatalogSha256,
    byte[] imageRefsSha256, byte[] fontRefsSha256, String createdAt, String archivedAt, byte[] sourceCodeBytes) {
    record Summary(String templateId, String versionId, String versionNo, String schemaVersion,
        String createdAt, String archivedAt) { }
    record Page(List<Summary> records, String total, int page, int pageSize) { }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    record Detail(String templateId, String versionId, String versionNo, String schemaVersion,
        String createdAt, String archivedAt, String componentsJson, String layoutJson,
        String semanticSha256, String fieldCatalogSha256, String imageRefsSha256, String fontRefsSha256,
        boolean semanticDigestVerified) { }

    Summary summary() {
        if (templateId == null || templateId <= 0 || versionId == null || versionId <= 0
            || versionNo == null || versionNo <= 0 || schemaVersion == null || schemaVersion.isBlank()
            || createdAt == null || semanticSha256 == null || semanticSha256.length != 32)
            throw new IllegalStateException("打印模板版本事实不完整");
        return new Summary(templateId.toString(), versionId.toString(), versionNo.toString(),
            schemaVersion, createdAt, archivedAt);
    }

    Detail detail() {
        var s = summary();
        return new Detail(s.templateId(), s.versionId(), s.versionNo(), schemaVersion, createdAt, archivedAt,
            componentsJson, layoutJson, hex(semanticSha256), hex(fieldCatalogSha256),
            hex(imageRefsSha256), hex(fontRefsSha256), PrintTemplateContent.semanticMatches(this));
    }

    private static String hex(byte[] bytes) {
        if (bytes == null) return null;
        if (bytes.length != 32) throw new IllegalStateException("打印模板版本摘要无效");
        return HexFormat.of().formatHex(bytes);
    }
}
