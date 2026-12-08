package com.fms.report;

import java.util.List;

public record ReportTemplateColumnSettingResponse(String templateCode, List<String> visibleColumns) {
}
