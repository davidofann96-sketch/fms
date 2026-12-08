package com.fms.external;

import java.util.List;

interface ExternalCallLogRepository {
    long nextId();
    ExternalCallLog save(ExternalCallLog log);
    List<ExternalCallLog> findByTenant(String tenantCode);
}
