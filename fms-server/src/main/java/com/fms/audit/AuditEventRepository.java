package com.fms.audit;

import java.util.List;

public interface AuditEventRepository {
    AuditEvent save(AuditEvent event);

    long nextId();

    List<AuditEvent> findByTenant(String tenantCode);

    void clear();
}
