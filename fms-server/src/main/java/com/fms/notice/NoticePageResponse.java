package com.fms.notice;

import java.util.List;

/** 分页通知接口响应，保持分页事实并使用同一编号响应转换。 */
public record NoticePageResponse(int page, int pageSize, long total, List<NoticeResponse> records) {
    static NoticePageResponse from(NoticePage source) {
        return new NoticePageResponse(source.page(), source.pageSize(), source.total(),
            source.records().stream().map(NoticeResponse::from).toList());
    }
}
