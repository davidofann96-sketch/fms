package com.fms.notice;

import java.util.List;

/** 通知中心固定每页二十条的分页结果。 */
public record NoticePage(int page, int pageSize, long total, List<Notice> records) { }
