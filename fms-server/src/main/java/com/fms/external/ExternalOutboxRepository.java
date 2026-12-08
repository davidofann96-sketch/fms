package com.fms.external;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

interface ExternalOutboxRepository {
    ExternalOutboxEvent enqueue(
        String tenantCode,
        String eventKey,
        String eventType,
        String payloadJson
    );

    Optional<ExternalOutboxEvent> findByEventKey(String eventKey);

    List<ExternalOutboxEvent> findDispatchable(String tenantCode, int limit, LocalDateTime now);

    boolean claim(long id, LocalDateTime claimUntil);

    void markDelivered(long id, LocalDateTime deliveredAt);

    void markFailed(long id, LocalDateTime nextAttemptAt, boolean dead);

    record ExternalOutboxEvent(
        long id,
        String tenantCode,
        String eventKey,
        String eventType,
        String payloadJson,
        String status,
        int attempts,
        LocalDateTime nextAttemptAt,
        LocalDateTime createTime,
        LocalDateTime deliveredAt
    ) {
    }
}
