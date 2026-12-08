package com.fms.external;

import com.fms.common.exception.BusinessException;
import org.springframework.http.HttpStatus;

/**
 * Carries a read-only mapping suggestion candidate across the failed command
 * transaction so the failure recorder can persist every rejection side effect
 * together after that transaction has rolled back.
 */
final class ExternalCodeMappingSuggestionRejection extends BusinessException {
    private final Candidate candidate;

    ExternalCodeMappingSuggestionRejection(int code, String message, Candidate candidate) {
        super(code, message, HttpStatus.UNPROCESSABLE_ENTITY);
        this.candidate = candidate;
    }

    Candidate candidate() {
        return candidate;
    }

    record Candidate(
        String dimensionType,
        String externalCode,
        String externalName,
        long targetValueId,
        String targetValueCode,
        String matchMethod,
        String suggestionReason,
        String notificationContent
    ) {
    }
}
