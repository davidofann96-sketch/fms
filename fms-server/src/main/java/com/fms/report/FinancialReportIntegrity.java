package com.fms.report;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;

/** 正式报表及其追加事件使用的固定内容摘要口径。 */
final class FinancialReportIntegrity {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS);

    private FinancialReportIntegrity() { }

    static FinancialReportSnapshotRow sealSnapshot(FinancialReportSnapshotRow row) {
        if (row == null) throw invalid();
        return new FinancialReportSnapshotRow(row.snapshotId(), row.year(), row.month(), row.reportType(), row.status(),
            row.templateCode(), row.templateName(), row.templateVersion(), row.periodType(), row.periodLabel(),
            row.periodStartMonth(), row.periodEndMonth(), row.generationMethod(), row.dataBasis(), row.preparedBy(),
            row.reviewedBy(), row.responsiblePerson(), row.visibleColumnsJson(), row.rowsJson(), row.validationJson(),
            snapshotContentSha256(row));
    }

    static String snapshotContentSha256(FinancialReportSnapshotRow row) {
        if (row == null) throw invalid();
        ObjectNode content = JSON.createObjectNode();
        text(content, "snapshot_id", row.snapshotId());
        number(content, "fiscal_year", row.year());
        number(content, "fiscal_month", row.month());
        text(content, "report_type", row.reportType());
        text(content, "template_code", row.templateCode());
        text(content, "template_name", row.templateName());
        text(content, "template_version", row.templateVersion());
        text(content, "period_type", row.periodType());
        text(content, "period_label", row.periodLabel());
        number(content, "period_start_month", row.periodStartMonth());
        number(content, "period_end_month", row.periodEndMonth());
        text(content, "generation_method", row.generationMethod());
        text(content, "data_basis", row.dataBasis());
        text(content, "prepared_by", row.preparedBy());
        text(content, "responsible_person", row.responsiblePerson());
        content.set("visible_columns_json", parse(row.visibleColumnsJson()));
        content.set("rows_json", parse(row.rowsJson()));
        content.set("validation_json", parse(row.validationJson()));
        return hash("financial-report.snapshot-content.v1", content);
    }

    static String financialReportEventKey(String eventId, String snapshotId) {
        ObjectNode target = JSON.createObjectNode();
        text(target, "snapshot_id", snapshotId);
        return eventKey("financial_report_event", eventId, target);
    }

    static String cashFlowChangeEventKey(String eventId, Integer year, Integer month, String itemKey) {
        ObjectNode target = JSON.createObjectNode();
        number(target, "fiscal_year", year);
        number(target, "fiscal_month", month);
        text(target, "item_key", itemKey);
        return eventKey("cash_flow_manual_item_change", eventId, target);
    }

    static String financialReportEventContentSha256(FinancialReportEventRow row) {
        if (row == null) throw invalid();
        ObjectNode content = JSON.createObjectNode();
        text(content, "event_id", row.eventId());
        text(content, "event_key", row.eventKey());
        text(content, "snapshot_id", row.snapshotId());
        text(content, "event_type", row.eventType());
        text(content, "before_status", row.beforeStatus());
        text(content, "after_status", row.afterStatus());
        text(content, "operator_name", row.operatorName());
        text(content, "occurred_at_iso", row.occurredAtIso());
        text(content, "reason", row.reason());
        text(content, "source_audit_scope", row.sourceAuditScope());
        number(content, "source_audit_event_id", row.sourceAuditEventId());
        return hash("financial-report.event-content.v1", content);
    }

    static String cashFlowChangeContentSha256(CashFlowManualItemChangeRow row) {
        if (row == null) throw invalid();
        ObjectNode content = JSON.createObjectNode();
        text(content, "event_id", row.eventId());
        text(content, "event_key", row.eventKey());
        number(content, "fiscal_year", row.year());
        number(content, "fiscal_month", row.month());
        text(content, "item_key", row.itemKey());
        number(content, "before_amount", row.beforeAmount());
        number(content, "after_amount", row.afterAmount());
        text(content, "operator_name", row.operatorName());
        text(content, "occurred_at_iso", row.occurredAtIso());
        text(content, "reason", row.reason());
        text(content, "source_audit_scope", row.sourceAuditScope());
        number(content, "source_audit_event_id", row.sourceAuditEventId());
        return hash("cash-flow-manual-change.content.v1", content);
    }

    static void validateSnapshot(FinancialReportSnapshotRow row) {
        if (row == null || row.contentSha256() == null || !row.contentSha256().matches("[0-9a-f]{64}")
            || !row.contentSha256().equals(snapshotContentSha256(row))) throw invalid();
    }

    private static String eventKey(String table, String eventId, ObjectNode target) {
        ObjectNode content = JSON.createObjectNode();
        text(content, "table", table);
        text(content, "event_id", eventId);
        content.set("target", target);
        return hash("financial-report.event-key.v1", content);
    }

    private static String hash(String domain, ObjectNode content) {
        try {
            return ReportTemplateVersionIntegrity.sha256Utf8(
                domain + "\n" + JSON.writeValueAsString(ReportTemplateVersionIntegrity.canonical(content)));
        } catch (IOException exception) {
            throw invalid();
        }
    }

    private static com.fasterxml.jackson.databind.JsonNode parse(String value) {
        try {
            return ReportTemplateVersionIntegrity.parse(value);
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
    }

    private static void text(ObjectNode target, String name, String value) {
        if (value == null) target.putNull(name); else target.put(name, value);
    }

    private static void number(ObjectNode target, String name, Number value) {
        if (value == null) target.putNull(name);
        else if (value instanceof java.math.BigDecimal decimal) target.put(name, decimal);
        else target.put(name, value.longValue());
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("财务报表完整性摘要无效");
    }
}
