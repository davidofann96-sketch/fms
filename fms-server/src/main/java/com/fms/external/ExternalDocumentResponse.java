package com.fms.external;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record ExternalDocumentResponse(
    @JsonProperty("voucher_id") long voucherId,
    @JsonProperty("business_no") String businessNo,
    @JsonProperty("voucher_no") String voucherNo,
    @JsonProperty("status_name") String statusName,
    boolean idempotent,
    String source,
    @JsonProperty("source_no") String sourceNo,
    @JsonProperty("source_version") int sourceVersion,
    List<ExternalDocumentDetail> details,
    List<ExternalDocumentDimension> dimensions,
    @JsonIgnore List<ExternalDocumentAttachment> attachments,
    @JsonProperty("request_id") String requestId,
    @JsonProperty("request_outcome") ExternalRequestOutcome requestOutcome,
    @JsonProperty("document_state") ExternalDocumentState documentState,
    @JsonProperty("accounting_status") String accountingStatus,
    @JsonProperty("voucher_chain") List<Long> voucherChain
) {
    public ExternalDocumentResponse(long voucherId, String businessNo, String voucherNo, String statusName, boolean idempotent) {
        this(voucherId, businessNo, voucherNo, statusName, idempotent, "", "", 0,
            List.of(), List.of(), List.of(), "", ExternalRequestOutcome.ACCEPTED,
            ExternalDocumentState.ACTIVE, statusName, List.of(voucherId));
    }

    public ExternalDocumentResponse(
        long voucherId, String businessNo, String voucherNo, String statusName, boolean idempotent,
        String source, String sourceNo, int sourceVersion, List<ExternalDocumentDetail> details,
        List<ExternalDocumentDimension> dimensions, List<ExternalDocumentAttachment> attachments
    ) {
        this(voucherId, businessNo, voucherNo, statusName, idempotent, source, sourceNo,
            sourceVersion, details, dimensions, attachments, "", ExternalRequestOutcome.ACCEPTED,
            ExternalDocumentState.ACTIVE, statusName, List.of(voucherId));
    }

    public ExternalDocumentResponse {
        details = details == null ? List.of() : List.copyOf(details);
        dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
        voucherChain = voucherChain == null ? List.of() : List.copyOf(voucherChain);
    }

    ExternalDocumentResponse asDuplicate() {
        return new ExternalDocumentResponse(voucherId, businessNo, voucherNo, statusName, true,
            source, sourceNo, sourceVersion, details, dimensions, attachments, requestId,
            requestOutcome, documentState, accountingStatus, voucherChain);
    }
}
