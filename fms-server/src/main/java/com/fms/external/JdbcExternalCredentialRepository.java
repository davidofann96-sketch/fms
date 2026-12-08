package com.fms.external;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
class JdbcExternalCredentialRepository extends InMemoryExternalCredentialRepository {
    private static final String NAMESPACE = "external-credential";
    private final JdbcJsonStateStore store;

    JdbcExternalCredentialRepository(JdbcJsonStateStore store) {
        this.store = store;
        store.loadAll(NAMESPACE, ExternalCredential.class).forEach(item -> {
            ExternalCredential migrated = item.source() == null || item.source().isBlank()
                ? new ExternalCredential(item.credentialId(), item.tenantCode(), "legacy-" + item.credentialId(),
                    item.systemName(), item.tokenHash(), item.enabled(), item.allowQuery(), item.createdAt(), item.updatedAt())
                : item;
            // 启动恢复只填充父类序列/缓存；持久化行已经存在，禁止启动时再次 UPSERT。
            super.save(migrated);
        });
    }

    @Override
    public synchronized ExternalCredential save(ExternalCredential credential) {
        ExternalCredential saved = super.save(credential);
        store.save(NAMESPACE, Long.toString(saved.credentialId()), saved);
        return saved;
    }

    @Override
    public synchronized void delete(long credentialId) {
        super.delete(credentialId);
        store.delete(NAMESPACE, Long.toString(credentialId));
    }

    @Override
    public synchronized Optional<ExternalCredential> findById(long credentialId) {
        return store.loadByKey(NAMESPACE, Long.toString(credentialId), ExternalCredential.class)
            .map(JdbcExternalCredentialRepository::migrateLegacySource);
    }

    @Override
    public synchronized List<ExternalCredential> findByTenant(String tenantCode) {
        return store.loadByTenant(NAMESPACE, tenantCode, ExternalCredential.class).stream()
            .map(JdbcExternalCredentialRepository::migrateLegacySource)
            .toList();
    }

    @Override
    public synchronized List<ExternalCredential> findByTokenHash(String tokenHash) {
        return store.loadByJsonField(NAMESPACE, "tokenHash", tokenHash, ExternalCredential.class).stream()
            .map(JdbcExternalCredentialRepository::migrateLegacySource)
            .toList();
    }

    private static ExternalCredential migrateLegacySource(ExternalCredential item) {
        if (item.source() != null && !item.source().isBlank()) return item;
        return new ExternalCredential(
            item.credentialId(), item.tenantCode(), "legacy-" + item.credentialId(),
            item.systemName(), item.tokenHash(), item.enabled(), item.allowQuery(), item.createdAt(), item.updatedAt(),
            item.preparerName(), item.description(), item.clientId(), item.scopes()
        );
    }

}
