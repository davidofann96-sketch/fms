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

@Repository
@Profile("external-in-memory")
class InMemoryExternalOutboxRepository implements ExternalOutboxRepository {
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalOutboxEvent> events = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> eventKeys = new ConcurrentHashMap<>();

    @Override
    public synchronized ExternalOutboxEvent enqueue(
        String tenantCode,
        String eventKey,
        String eventType,
        String payloadJson
    ) {
        if (eventKeys.containsKey(eventKey)) {
            throw new IllegalStateException("External outbox event already exists.");
        }
        long id = ids.incrementAndGet();
        ExternalOutboxEvent event = new ExternalOutboxEvent(
            id,
            tenantCode,
            eventKey,
            eventType,
            payloadJson,
            "PENDING",
            0,
            null,
            LocalDateTime.now(),
            null
        );
        events.put(id, event);
        eventKeys.put(eventKey, id);
        return event;
    }

    @Override
    public Optional<ExternalOutboxEvent> findByEventKey(String eventKey) {
        Long id = eventKeys.get(eventKey);
        return id == null ? Optional.empty() : Optional.ofNullable(events.get(id));
    }

    @Override
    public List<ExternalOutboxEvent> findDispatchable(String tenantCode, int limit, LocalDateTime now) {
        LocalDateTime reference = now == null ? LocalDateTime.now() : now;
        return events.values().stream()
            .filter(event -> !"TEST_VOUCHER".equals(event.eventType()))
            .filter(event -> tenantCode == null || Objects.equals(event.tenantCode(), tenantCode))
            .filter(event -> isDispatchable(event, reference))
            .sorted(Comparator.comparingLong(ExternalOutboxEvent::id))
            .limit(Math.max(0, limit))
            .toList();
    }

    @Override
    public synchronized boolean claim(long id, LocalDateTime claimUntil) {
        ExternalOutboxEvent current = events.get(id);
        if (current == null || !isDispatchable(current, LocalDateTime.now())) {
            return false;
        }
        events.put(id, new ExternalOutboxEvent(
            current.id(), current.tenantCode(), current.eventKey(), current.eventType(), current.payloadJson(),
            "PROCESSING", current.attempts(), claimUntil, current.createTime(), current.deliveredAt()
        ));
        return true;
    }

    @Override
    public synchronized void markDelivered(long id, LocalDateTime deliveredAt) {
        ExternalOutboxEvent current = events.get(id);
        if (current == null || !"PROCESSING".equals(current.status())) {
            throw new IllegalStateException("External outbox event is not claimed.");
        }
        events.put(id, new ExternalOutboxEvent(
            current.id(), current.tenantCode(), current.eventKey(), current.eventType(), current.payloadJson(),
            "DELIVERED", current.attempts(), null, current.createTime(), deliveredAt
        ));
    }

    @Override
    public synchronized void markFailed(long id, LocalDateTime nextAttemptAt, boolean dead) {
        ExternalOutboxEvent current = events.get(id);
        if (current == null || !"PROCESSING".equals(current.status())) {
            throw new IllegalStateException("External outbox event is not claimed.");
        }
        events.put(id, new ExternalOutboxEvent(
            current.id(), current.tenantCode(), current.eventKey(), current.eventType(), current.payloadJson(),
            dead ? "DEAD" : "PENDING", current.attempts() + 1, dead ? null : nextAttemptAt,
            current.createTime(), current.deliveredAt()
        ));
    }

    private boolean isDispatchable(ExternalOutboxEvent event, LocalDateTime now) {
        if ("PENDING".equals(event.status())) {
            return event.nextAttemptAt() == null || !event.nextAttemptAt().isAfter(now);
        }
        return "PROCESSING".equals(event.status())
            && event.nextAttemptAt() != null
            && !event.nextAttemptAt().isAfter(now);
    }
}
