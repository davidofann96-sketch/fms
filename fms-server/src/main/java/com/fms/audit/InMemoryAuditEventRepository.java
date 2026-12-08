package com.fms.audit;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("audit-in-memory")
class InMemoryAuditEventRepository implements AuditEventRepository {
    private final AtomicLong idSequence = new AtomicLong(0);
    private final ConcurrentHashMap<Long, AuditEvent> events = new ConcurrentHashMap<>();

    @Override
    public AuditEvent save(AuditEvent event) {
        events.put(event.eventId(), event);
        return event;
    }

    @Override
    public long nextId() {
        return idSequence.incrementAndGet();
    }

    @Override
    public List<AuditEvent> findByTenant(String tenantCode) {
        return events.values().stream()
            .filter(event -> event.tenantCode().equals(tenantCode))
            .sorted(Comparator.comparing(AuditEvent::createTime).reversed())
            .toList();
    }

    @Override
    public void clear() {
        events.clear();
        idSequence.set(0);
    }
}
