package com.fms.external;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

interface ExternalDocumentAggregateRepository {
    ExternalDocumentAggregate create(
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String status
    );

    ExternalDocumentAggregate create(
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String status,
        Long currentVoucherId
    );

    /** Atomically claims the initial business identity before accounting side effects are started. */
    InitialClaim claimInitial(
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String status
    );

    Optional<ExternalDocumentAggregate> findAggregate(
        String tenantCode,
        String sourceCode,
        String sourceNo
    );

    /** Finds and locks an aggregate for a versioned update or cancellation. */
    default Optional<ExternalDocumentAggregate> findAggregateForUpdate(
        String tenantCode,
        String sourceCode,
        String sourceNo
    ) {
        return findAggregate(tenantCode, sourceCode, sourceNo);
    }

    Optional<ExternalDocumentAggregate> findById(long id);

    /** Returns only aggregates belonging to the supplied tenant. */
    default List<ExternalDocumentAggregate> findByTenant(String tenantCode) {
        return List.of();
    }

    Optional<ExternalDocumentAggregate> findByVoucherId(long voucherId, String tenantCode);

    boolean compareAndSetVersion(
        long id,
        int expectedVersion,
        int nextVersion,
        String nextStatus,
        Long currentVoucherId
    );

    /** Completes a claimed initial aggregate without inserting a second aggregate row. */
    boolean completeInitialVoucher(long id, long voucherId);

    boolean compareAndSetState(
        long id,
        int expectedVersion,
        String expectedState,
        String nextState
    );

    boolean updateManagement(
        long id,
        String managementMode,
        String nextState
    );

    record ExternalDocumentAggregate(
        long id,
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int currentVersion,
        String documentStatus,
        Long currentVoucherId,
        LocalDateTime updateTime,
        String managementMode
    ) {
    }

    record InitialClaim(ExternalDocumentAggregate aggregate, boolean claimed) {
    }
}
