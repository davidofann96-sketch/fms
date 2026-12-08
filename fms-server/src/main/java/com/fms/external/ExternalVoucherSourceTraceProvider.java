package com.fms.external;

import com.fms.voucher.VoucherSourceTraceProvider;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 从外部单据不可变版本链解析凭证来源请求和单据类型。 */
@Component
class ExternalVoucherSourceTraceProvider implements VoucherSourceTraceProvider {
    private final ExternalVoucherLinkRepository links;
    private final ExternalDocumentVersionRepository versions;
    private final ExternalDocumentAggregateRepository documents;
    private final ExternalRequestEventRepository events;

    ExternalVoucherSourceTraceProvider(
        ExternalVoucherLinkRepository links,
        ExternalDocumentVersionRepository versions,
        ExternalDocumentAggregateRepository documents,
        ExternalRequestEventRepository events
    ) {
        this.links = links;
        this.versions = versions;
        this.documents = documents;
        this.events = events;
    }

    @Override
    public Optional<VoucherSourceTrace> find(String tenantCode, long voucherId) {
        return links.findByVoucherId(voucherId)
            .flatMap(link -> versions.findById(link.documentVersionId()))
            .filter(version -> documents.findById(version.documentId())
                .map(document -> tenantCode.equals(document.tenantCode()))
                .orElse(false))
            .flatMap(version -> events.findById(version.requestEventId())
                .map(event -> new VoucherSourceTrace(event.requestId(), version.documentType())));
    }
}
