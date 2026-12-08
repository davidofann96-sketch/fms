package com.fms.notice;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/** 本人详情和铃铛只接收已按当前资格投影的数据。 */
public record NoticeDetail(String noticeId, NoticeType type, String title, String content, OffsetDateTime occurredAt,
        @JsonProperty("isRead") boolean isRead, OffsetDateTime readAt, Target target,
        @JsonInclude(JsonInclude.Include.NON_NULL) Delivery delivery) {
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    static NoticeDetail from(Notice notice, Target target, Delivery delivery) {
        return new NoticeDetail(Long.toString(notice.id()), notice.type(), notice.title(), notice.content(),
            zoned(notice.createdAt()), notice.read(), zoned(notice.readAt()), target, delivery);
    }

    static OffsetDateTime zoned(LocalDateTime time) {
        return time == null ? null : time.atZone(BUSINESS_ZONE).toOffsetDateTime();
    }

    public record Target(String type, String ref, OffsetDateTime expiresAt) { }
    public record Delivery(String inApp, String wecom) { }
    public record Latest(String noticeId, NoticeType type, String title, OffsetDateTime occurredAt, @com.fasterxml.jackson.annotation.JsonProperty("isRead") boolean isRead) { }
    public record UnreadSummary(String unreadCount, List<Latest> latest) {
        static UnreadSummary from(List<Notice> visibleUnread) {
            return new UnreadSummary(Integer.toString(visibleUnread.size()), visibleUnread.stream().limit(5)
                .map(n -> new Latest(Long.toString(n.id()), n.type(), n.title(), zoned(n.createdAt()), n.read())).toList());
        }
    }
}
