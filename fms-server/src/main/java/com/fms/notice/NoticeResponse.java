package com.fms.notice;

import java.time.LocalDateTime;
import java.util.Objects;

/** 通知接口响应；字符串编号不改变领域模型及旧持久化JSON格式。 */
public record NoticeResponse(String id, String tenantCode, long userId, String eventKey, NoticeType type,
    String title, String content, String targetPath, boolean read, LocalDateTime readAt,
    boolean deleted, LocalDateTime deletedAt, LocalDateTime createdAt) {

    static NoticeResponse from(Notice source) {
        Objects.requireNonNull(source, "通知响应来源不能缺失");
        return new NoticeResponse(Long.toString(source.id()), source.tenantCode(), source.userId(), source.eventKey(),
            source.type(), source.title(), source.content(), source.targetPath(), source.read(), source.readAt(),
            source.deleted(), source.deletedAt(), source.createdAt());
    }
}
