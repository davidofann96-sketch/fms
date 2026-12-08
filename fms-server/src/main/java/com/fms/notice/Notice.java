package com.fms.notice;

import java.time.LocalDateTime;

public record Notice(
    long id,
    String tenantCode,
    long userId,
    String eventKey,
    NoticeType type,
    String title,
    String content,
    String targetPath,
    boolean read,
    LocalDateTime readAt,
    boolean deleted,
    LocalDateTime deletedAt,
    LocalDateTime createdAt
) {
    public Notice markRead(LocalDateTime now) {
        return read ? this : new Notice(id, tenantCode, userId, eventKey, type, title, content, targetPath,
            true, now, deleted, deletedAt, createdAt);
    }

    public Notice markDeleted(LocalDateTime now) {
        return deleted ? this : new Notice(id, tenantCode, userId, eventKey, type, title, content, targetPath,
            read, readAt, true, now, createdAt);
    }
}
