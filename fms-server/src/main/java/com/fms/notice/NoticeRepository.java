package com.fms.notice;

import java.util.List;
import java.util.Optional;

public interface NoticeRepository {
    long nextId();
    Notice save(Notice notice);
    Optional<Notice> findByUserAndEventKey(String tenantCode, long userId, String eventKey);
    Optional<Notice> findById(long id);
    List<Notice> findByUser(String tenantCode, long userId, boolean unreadOnly);
    List<Notice> findAll();
    boolean deleteById(long id);
}
