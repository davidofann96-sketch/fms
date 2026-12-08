package com.fms.external;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/**
 * Volatile repository used by the default (non-test) profile.
 *
 * The test profile uses the JDBC implementation so request history survives
 * restarts. The default profile still needs a complete application graph for
 * local development and does not silently depend on the test schema.
 */
@Repository
@Profile("external-in-memory")
class InMemoryExternalRequestEventRepository implements ExternalRequestEventRepository {
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalRequestEvent> events = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> requestIds = new ConcurrentHashMap<>();

    @Override
    public synchronized ExternalRequestEvent insertAttempt(ExternalRequestAttempt attempt) {
        Objects.requireNonNull(attempt, "External request attempt is required.");
        if (requestIds.containsKey(attempt.requestId())) {
            throw new IllegalStateException("External request event request id already exists.");
        }
        long id = ids.incrementAndGet();
        ExternalRequestEvent event = new ExternalRequestEvent(
            id,
            attempt.requestId(),
            attempt.tenantCode(),
            attempt.sourceCode(),
            attempt.sourceNo(),
            attempt.sourceVersion(),
            attempt.action(),
            attempt.bodySha256(),
            attempt.encryptedBody(),
            "PROCESSING",
            null,
            null,
            LocalDateTime.now()
        );
        events.put(id, event);
        requestIds.put(attempt.requestId(), id);
        return event;
    }

    @Override
    public Optional<ExternalRequestEvent> findByRequestId(String requestId) {
        Long id = requestIds.get(requestId);
        return id == null ? Optional.empty() : findById(id);
    }

    @Override
    public Optional<ExternalRequestEvent> findById(long id) {
        return Optional.ofNullable(events.get(id));
    }

    @Override
    public List<ExternalRequestEvent> findByDocument(
        String tenantCode,
        String sourceCode,
        String sourceNo
    ) {
        return events.values().stream()
            .filter(event -> Objects.equals(event.tenantCode(), tenantCode))
            .filter(event -> Objects.equals(event.sourceCode(), sourceCode))
            .filter(event -> Objects.equals(event.sourceNo(), sourceNo))
            .sorted(Comparator.comparingLong(ExternalRequestEvent::id))
            .toList();
    }

    @Override
    public List<ExternalRequestEvent> findChangesAfter(
        String tenantCode,
        String sourceCode,
        long cursor,
        int limit
    ) {
        return events.values().stream()
            .filter(event -> Objects.equals(event.tenantCode(), tenantCode))
            .filter(event -> Objects.equals(event.sourceCode(), sourceCode))
            .filter(event -> event.id() > cursor)
            .sorted(Comparator.comparingLong(ExternalRequestEvent::id))
            .limit(Math.max(0, limit))
            .toList();
    }

    @Override
    public List<ExternalRequestEvent> findRejected(String tenantCode, int limit) {
        return events.values().stream()
            .filter(event -> Objects.equals(event.tenantCode(), tenantCode))
            .filter(event -> "BUSINESS_REJECTED".equals(event.outcome())
                || "TECHNICAL_FAILED".equals(event.outcome())
                || "FAILED".equals(event.outcome()))
            .sorted(Comparator.comparingLong(ExternalRequestEvent::id).reversed())
            .limit(Math.max(0, limit))
            .toList();
    }

    @Override
    public synchronized void saveResponse(long id, String outcome, String responseJson, String errorCode) {
        ExternalRequestEvent current = events.get(id);
        if (current == null) {
            throw new IllegalArgumentException("External request event was not found.");
        }
        if ("BUSINESS_REJECTED".equals(current.outcome())) {
            throw new IllegalStateException("Business-rejected external request event is immutable.");
        }
        events.put(id, new ExternalRequestEvent(
            current.id(),
            current.requestId(),
            current.tenantCode(),
            current.sourceCode(),
            current.sourceNo(),
            current.sourceVersion(),
            current.action(),
            current.bodySha256(),
            current.encryptedBody(),
            outcome,
            responseJson,
            errorCode,
            current.createTime()
        ));
    }
}
