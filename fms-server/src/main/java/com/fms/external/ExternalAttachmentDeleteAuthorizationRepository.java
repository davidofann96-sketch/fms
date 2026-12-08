package com.fms.external;

import java.util.List;
import java.util.Optional;

/** Persistence boundary for append-only lifecycle authorization envelopes. */
interface ExternalAttachmentDeleteAuthorizationRepository {
    ExternalAttachmentDeleteAuthorizationRecord saveEnvelope(
        ExternalAttachmentDeleteAuthorizationRecord envelope
    );

    ExternalAttachmentDeleteAuthorizationItemRecord saveItem(
        ExternalAttachmentDeleteAuthorizationItemRecord item
    );

    Optional<ExternalAttachmentDeleteAuthorizationRecord> findById(long id);

    Optional<ExternalAttachmentDeleteAuthorizationRecord> findByOperationId(String operationId);

    Optional<ExternalAttachmentDeleteAuthorizationRecord> findLatestByTenant(String tenantCode);

    List<ExternalAttachmentDeleteAuthorizationItemRecord> findItems(long authorizationId);
}
