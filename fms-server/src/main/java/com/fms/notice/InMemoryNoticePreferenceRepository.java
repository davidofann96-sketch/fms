package com.fms.notice;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
class InMemoryNoticePreferenceRepository implements NoticePreferenceRepository {
    private final ConcurrentHashMap<String, NoticePreference> preferences = new ConcurrentHashMap<>();

    @Override
    public Optional<NoticePreference> find(String tenantCode, long userId, NoticeType type) {
        return Optional.ofNullable(preferences.get(key(tenantCode, userId, type)));
    }

    @Override
    public NoticePreference save(NoticePreference preference) {
        preferences.put(key(preference.tenantCode(), preference.userId(), preference.type()), preference);
        return preference;
    }

    private String key(String tenantCode, long userId, NoticeType type) {
        return tenantCode + ':' + userId + ':' + type.name();
    }
}
