package com.fms.external;

import java.time.LocalDateTime;

/** Immutable historical use of one external code mapping in a document version. */
record ExternalCodeMappingReference(
    long referenceId,
    long documentId,
    String source,
    String sourceNo,
    int sourceVersion,
    Long voucherId,
    LocalDateTime createdAt,
    String description
) {
}
