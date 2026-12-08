package com.fms.notice;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record NoticeBatchDeleteRequest(@NotEmpty @JsonDeserialize(contentUsing = NoticeIdDeserializer.class)
    List<Long> noticeIds) {
}
