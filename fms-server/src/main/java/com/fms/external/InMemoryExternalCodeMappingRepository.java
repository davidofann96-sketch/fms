package com.fms.external;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalCodeMappingRepository implements ExternalCodeMappingRepository {
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalCodeMapping> mappings = new ConcurrentHashMap<>();
    public long nextId() { return ids.incrementAndGet(); }
    public ExternalCodeMapping save(ExternalCodeMapping mapping) { mappings.put(mapping.mappingId(), mapping); ids.accumulateAndGet(mapping.mappingId(), Math::max); return mapping; }
    public void delete(long mappingId) { mappings.remove(mappingId); }
    public Optional<ExternalCodeMapping> findById(long mappingId) { return Optional.ofNullable(mappings.get(mappingId)); }
    public List<ExternalCodeMapping> findByTenant(String tenantCode) { return mappings.values().stream().filter(item -> item.tenantCode().equals(tenantCode)).toList(); }
}
