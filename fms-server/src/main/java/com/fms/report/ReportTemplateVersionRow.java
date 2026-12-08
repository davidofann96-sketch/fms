package com.fms.report;

/** 不可变版本表行；原始行须校验后才能进入历史展示或完整配置服务。 */
record ReportTemplateVersionRow(
    String templateCode,
    String versionCode,
    String configurationState,
    String versionOrigin,
    String missingFieldsJson,
    String originalPayloadJson,
    String originalPayloadSha256,
    String templateMetadataJson,
    String linesJson,
    String visibleColumnsJson,
    String subjectVersionCode,
    String originalPublishedAtIso,
    String reason,
    String operatorName,
    String changeSummary,
    String contentSha256
) {
}
