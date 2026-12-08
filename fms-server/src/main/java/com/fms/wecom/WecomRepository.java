package com.fms.wecom;

import java.util.Optional;

interface WecomRepository {
    WecomConfigRecord saveConfig(WecomConfigRecord config);

    Optional<WecomConfigRecord> findConfig(String tenantCode);

    void clear();
}
