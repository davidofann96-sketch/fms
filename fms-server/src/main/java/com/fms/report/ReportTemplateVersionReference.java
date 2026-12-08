package com.fms.report;

/** 当前模板行的锁定引用；未形成版本时允许为 null，不补造首次版本。 */
record ReportTemplateVersionReference(String templateCode, String currentVersion) {
}
