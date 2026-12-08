package com.fms.external;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

interface ExternalVoucherLinkRepository {
    ExternalVoucherLink saveVoucherLink(long documentVersionId, long voucherId, String linkType);

    List<ExternalVoucherLink> findByDocumentVersionId(long documentVersionId);

    List<ExternalVoucherLink> findByDocumentId(long documentId);

    Optional<ExternalVoucherLink> findByVoucherId(long voucherId);

    record ExternalVoucherLink(
        long id,
        long documentVersionId,
        long voucherId,
        String linkType,
        LocalDateTime createTime
    ) {
    }
}
