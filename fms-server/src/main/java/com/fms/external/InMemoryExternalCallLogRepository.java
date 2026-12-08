package com.fms.external;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalCallLogRepository implements ExternalCallLogRepository {
    private final AtomicLong ids = new AtomicLong();
    private final List<ExternalCallLog> logs = new CopyOnWriteArrayList<>();
    public long nextId() { return ids.incrementAndGet(); }
    public ExternalCallLog save(ExternalCallLog log) { ids.accumulateAndGet(log.logId(), Math::max); logs.add(log); return log; }
    public List<ExternalCallLog> findByTenant(String tenantCode) { return logs.stream().filter(log -> log.tenantCode().equals(tenantCode)).toList(); }
}
