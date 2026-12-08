package com.fms.external;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record ExternalDocumentRequest(
    String source,
    @JsonProperty("source_no") String sourceNo,
    String action,
    @JsonProperty("doc_type") String documentType,
    @JsonProperty("biz_date") LocalDate bizDate,
    BigDecimal amount,
    @JsonProperty("tax_amount") BigDecimal taxAmount,
    String summary,
    @JsonProperty("source_version") Integer sourceVersion,
    List<ExternalDocumentDetail> details,
    List<ExternalDocumentDimension> dimensions,
    @JsonIgnore List<ExternalDocumentAttachment> attachments,
    @JsonProperty("request_id") String requestId,
    @JsonProperty("schema_version") Integer schemaVersion,
    String currency,
    @JsonProperty("attachment_ids") List<String> attachmentIds,
    @JsonProperty("cancel_reason") String cancelReason,
    @JsonProperty("custom_fields") Map<String, Object> customFields
) {
    public ExternalDocumentRequest(
        String source, String sourceNo, String action, String documentType, LocalDate bizDate,
        BigDecimal amount, BigDecimal taxAmount, String summary, Integer sourceVersion
    ) {
        this(source, sourceNo, action, documentType, bizDate, amount, taxAmount, summary,
            sourceVersion, List.of(), List.of(), List.of(), null, 1, "CNY", List.of(), null, Map.of());
    }

    public ExternalDocumentRequest(
        String source, String sourceNo, String action, String documentType, LocalDate bizDate,
        BigDecimal amount, BigDecimal taxAmount, String summary, Integer sourceVersion,
        List<ExternalDocumentDetail> details, List<ExternalDocumentDimension> dimensions,
        List<ExternalDocumentAttachment> attachments
    ) {
        this(source, sourceNo, action, documentType, bizDate, amount, taxAmount, summary,
            sourceVersion, details, dimensions, attachments, null, 1, "CNY", List.of(), null, Map.of());
    }
    public ExternalDocumentRequest {
        details = details == null ? List.of() : List.copyOf(details);
        dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
        attachmentIds = attachmentIds == null ? List.of() : List.copyOf(attachmentIds);
        // 字段模型需区分未提交的键和显式 null，保留原输入到模型校验。
        customFields = customFields == null || customFields.isEmpty()
            ? Map.of()
            : Collections.unmodifiableMap(new LinkedHashMap<>(customFields));
    }
}
