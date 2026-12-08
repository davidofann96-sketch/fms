package com.fms.external;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
class JdbcExternalDocumentRepository extends InMemoryExternalDocumentRepository {
    private static final String NAMESPACE = "external-document";
    private final JdbcJsonStateStore store;

    JdbcExternalDocumentRepository(JdbcJsonStateStore store) {
        this.store = store;
        // 启动恢复只填充父类序列/缓存；禁止再次写入已有持久化行。
        store.loadAll(NAMESPACE, ExternalDocumentRecord.class).forEach(super::save);
    }

    @Override
    public synchronized ExternalDocumentRecord save(ExternalDocumentRecord document) {
        ExternalDocumentRecord saved = super.save(document);
        store.save(NAMESPACE, Long.toString(saved.documentId()), saved);
        return saved;
    }

    @Override
    public synchronized Optional<ExternalDocumentRecord> find(String tenantCode, String source, String sourceNo) {
        LinkedHashMap<String, Object> fields = new LinkedHashMap<>();
        fields.put("tenantCode", tenantCode);
        fields.put("source", source);
        fields.put("sourceNo", sourceNo);
        return store.loadByJsonFields(NAMESPACE, fields, ExternalDocumentRecord.class).stream().findFirst();
    }

    @Override
    public synchronized Optional<ExternalDocumentRecord> findByVoucherId(long voucherId) {
        return store.loadByJsonField(NAMESPACE, "voucherId", voucherId, ExternalDocumentRecord.class)
            .stream().findFirst();
    }

    @Override
    public synchronized Optional<ExternalDocumentRecord> findByVoucherId(long voucherId, String tenantCode) {
        LinkedHashMap<String, Object> fields = new LinkedHashMap<>();
        fields.put("tenantCode", tenantCode);
        fields.put("voucherId", voucherId);
        return store.loadByJsonFields(NAMESPACE, fields, ExternalDocumentRecord.class).stream().findFirst();
    }

    @Override
    public synchronized List<ExternalDocumentRecord> findByTenant(String tenantCode) {
        return store.loadByTenant(NAMESPACE, tenantCode, ExternalDocumentRecord.class);
    }
}
