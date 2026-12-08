package com.fms.report;

import java.util.List;

public record ReportTemplateColumnSettingRequest(List<String> visibleColumns) {
}
