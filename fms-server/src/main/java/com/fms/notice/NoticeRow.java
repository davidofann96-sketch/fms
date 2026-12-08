package com.fms.notice;

/** 通知目标行；不含隔离企业列，本身不授予表组或接收人访问能力。 */
public record NoticeRow(Long noticeId, Long userId, String eventKey, String noticeType,
    String title, String content, String targetPath, Integer isRead, String readAtIso,
    Integer isDeleted, String deletedAtIso, String occurredAtIso) {

    public NoticeRow {
        NoticeRowValues.positiveId(noticeId, "通知ID");
        NoticeRowValues.positiveId(userId, "接收人ID");
        NoticeRowValues.text(eventKey, "业务事件键", false);
        NoticeRowValues.type(noticeType);
        NoticeRowValues.text(title, "通知标题", true);
        NoticeRowValues.text(content, "通知正文", true);
        NoticeRowValues.text(targetPath, "通知目标", true);
        NoticeRowValues.flag(isRead, "已读标志");
        NoticeRowValues.flag(isDeleted, "删除标志");
        NoticeRowValues.time(readAtIso, "已读时间", true);
        NoticeRowValues.time(deletedAtIso, "删除时间", true);
        NoticeRowValues.time(occurredAtIso, "通知生成时间", false);
    }

    static NoticeRow from(Notice notice) {
        NoticeRowValues.required(notice, "通知来源");
        return new NoticeRow(notice.id(), notice.userId(), notice.eventKey(), notice.type() == null ? null : notice.type().name(),
            notice.title(), notice.content(), notice.targetPath(), notice.read() ? 1 : 0,
            NoticeRowValues.encodeTime(notice.readAt(), "已读时间"), notice.deleted() ? 1 : 0,
            NoticeRowValues.encodeTime(notice.deletedAt(), "删除时间"),
            NoticeRowValues.encodeTime(notice.createdAt(), "通知生成时间"));
    }

    /** 调用方必须先从可信表组路由核实企业；转换不作授权判断。 */
    Notice toNotice(String trustedTenantCode) {
        NoticeRowValues.required(trustedTenantCode, "可信企业编码");
        return new Notice(noticeId, trustedTenantCode, userId, eventKey, NoticeType.valueOf(noticeType),
            title, content, targetPath, isRead == 1, NoticeRowValues.time(readAtIso, "已读时间", true),
            isDeleted == 1, NoticeRowValues.time(deletedAtIso, "删除时间", true),
            NoticeRowValues.time(occurredAtIso, "通知生成时间", false));
    }
}
