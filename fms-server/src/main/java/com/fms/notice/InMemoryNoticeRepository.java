package com.fms.notice;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryNoticeRepository implements NoticeRepository {
    private final AtomicLong idSequence = new AtomicLong();
    private final ConcurrentHashMap<Long, Notice> notices = new ConcurrentHashMap<>();

    @Override
    public long nextId() {
        return idSequence.incrementAndGet();
    }

    @Override
    public Notice save(Notice notice) {
        notices.put(notice.id(), notice);
        idSequence.accumulateAndGet(notice.id(), Math::max);
        return notice;
    }

    @Override
    public Optional<Notice> findByUserAndEventKey(String tenantCode, long userId, String eventKey) {
        return notices.values().stream()
            .filter(item -> item.tenantCode().equals(tenantCode))
            .filter(item -> item.userId() == userId)
            .filter(item -> item.eventKey().equals(eventKey))
            .findFirst();
    }

    @Override
    public Optional<Notice> findById(long id) {
        return Optional.ofNullable(notices.get(id));
    }

    @Override
    public List<Notice> findByUser(String tenantCode, long userId, boolean unreadOnly) {
        return notices.values().stream()
            .filter(item -> item.tenantCode().equals(tenantCode))
            .filter(item -> item.userId() == userId)
            .filter(item -> !item.deleted())
            .filter(item -> !unreadOnly || !item.read())
            .sorted(Comparator.comparing(Notice::createdAt).reversed())
            .toList();
    }

    @Override
    public List<Notice> findAll() {
        return List.copyOf(notices.values());
    }

    @Override
    public boolean deleteById(long id) {
        return notices.remove(id) != null;
    }
}
