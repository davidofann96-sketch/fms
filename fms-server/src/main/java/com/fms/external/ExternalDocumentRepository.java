package com.fms.external;

import java.util.List;
import java.util.Optional;

interface ExternalDocumentRepository {
    long nextId();
    ExternalDocumentRecord save(ExternalDocumentRecord document);
    Optional<ExternalDocumentRecord> find(String tenantCode, String source, String sourceNo);
    Optional<ExternalDocumentRecord> findByVoucherId(long voucherId);

    List<ExternalDocumentRecord> findByTenant(String tenantCode);

    default Optional<ExternalDocumentRecord> findByVoucherId(long voucherId, String tenantCode) {
        return findByVoucherId(voucherId).filter(document -> document.tenantCode().equals(tenantCode));
    }
}
