package com.fms.notice;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.Optional;

/** 旧通知偏好 JSON 存储的显式兼容夹具；不由 Spring 自动装配，也不启动时预载旧记录。 */
class JdbcNoticePreferenceRepository extends InMemoryNoticePreferenceRepository {
    private static final String NAMESPACE = "notice-preference";
    private final JdbcJsonStateStore store;

    JdbcNoticePreferenceRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override
    public synchronized NoticePreference save(NoticePreference preference) {
        NoticePreference saved = super.save(preference);
        store.save(NAMESPACE, key(saved), saved);
        return saved;
    }

    private String key(NoticePreference preference) {
        return preference.tenantCode() + ':' + preference.userId() + ':' + preference.type().name();
    }
}
