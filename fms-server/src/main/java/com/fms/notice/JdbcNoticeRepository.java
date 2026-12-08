package com.fms.notice;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** 旧通知 JSON 存储的显式兼容夹具；不由 Spring 自动装配，也不启动时预载旧记录。 */
class JdbcNoticeRepository extends InMemoryNoticeRepository {
    private static final String NAMESPACE = "notice";
    private final JdbcJsonStateStore store;

    JdbcNoticeRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override
    public synchronized Notice save(Notice notice) {
        Notice saved = super.save(notice);
        store.save(NAMESPACE, Long.toString(saved.id()), saved);
        return saved;
    }

    /**
     * test profile 下读取必须以事务绑定的 JDBC 状态为准。
     *
     * <p>父类缓存只用于启动时恢复序列；如果外层业务事务回滚，父类
     * {@code save} 已经写入的对象可能暂时留在进程内。所有业务读取都从
     * {@link JdbcJsonStateStore} 读取，避免把该缓存残留当成已提交通知。</p>
     */
    @Override
    public synchronized Optional<Notice> findByUserAndEventKey(
        String tenantCode, long userId, String eventKey
    ) {
        return store.loadByTenant(NAMESPACE, tenantCode, Notice.class).stream()
            .filter(notice -> notice.userId() == userId)
            .filter(notice -> eventKey.equals(notice.eventKey()))
            .findFirst();
    }

    @Override
    public synchronized Optional<Notice> findById(long id) {
        return store.loadByKey(NAMESPACE, Long.toString(id), Notice.class);
    }

    @Override
    public synchronized List<Notice> findByUser(String tenantCode, long userId, boolean unreadOnly) {
        return store.loadByTenant(NAMESPACE, tenantCode, Notice.class).stream()
            .filter(notice -> notice.userId() == userId)
            .filter(notice -> !notice.deleted())
            .filter(notice -> !unreadOnly || !notice.read())
            .sorted(Comparator.comparing(Notice::createdAt).reversed())
            .toList();
    }

    @Override
    public synchronized List<Notice> findAll() {
        return store.loadAll(NAMESPACE, Notice.class);
    }

    @Override
    public synchronized boolean deleteById(long id) {
        boolean exists = store.loadByKey(NAMESPACE, Long.toString(id), Notice.class).isPresent();
        if (!exists) return false;
        store.delete(NAMESPACE, Long.toString(id));
        super.deleteById(id);
        return true;
    }
}
