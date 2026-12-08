package com.fms.wecom;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
class InMemoryWecomRepository implements WecomRepository {
    private final ConcurrentHashMap<String, WecomConfigRecord> configs = new ConcurrentHashMap<>();
    private final Object transactionResourceKey = new Object();

    @Override
    public WecomConfigRecord saveConfig(WecomConfigRecord config) {
        rememberBefore(config.tenantCode());
        configs.put(config.tenantCode(), config);
        return config;
    }

    @Override
    public Optional<WecomConfigRecord> findConfig(String tenantCode) {
        return Optional.ofNullable(configs.get(tenantCode));
    }

    @Override
    public void clear() {
        configs.clear();
    }

    private void rememberBefore(String tenantCode) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        @SuppressWarnings("unchecked")
        var original = (java.util.Map<String, Optional<WecomConfigRecord>>)
            TransactionSynchronizationManager.getResource(transactionResourceKey);
        if (original == null) {
            original = new java.util.HashMap<>();
            TransactionSynchronizationManager.bindResource(transactionResourceKey, original);
            var originals = original;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    try {
                        if (status == STATUS_ROLLED_BACK || status == STATUS_UNKNOWN) {
                            originals.forEach((code, before) -> before.ifPresentOrElse(
                                value -> configs.put(code, value),
                                () -> configs.remove(code)
                            ));
                        }
                    } finally {
                        if (TransactionSynchronizationManager.hasResource(transactionResourceKey)) {
                            TransactionSynchronizationManager.unbindResource(transactionResourceKey);
                        }
                    }
                }
            });
        }
        original.putIfAbsent(tenantCode, Optional.ofNullable(configs.get(tenantCode)));
    }
}
