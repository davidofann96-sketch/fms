package com.fms.notice;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;

public record NoticePreferenceUpdateRequest(boolean inAppEnabled, boolean wecomEnabled) {
    @JsonCreator(mode=JsonCreator.Mode.DELEGATING)
    public static NoticePreferenceUpdateRequest parse(JsonNode body) {
        if (body==null || !body.isObject() || body.size()!=2 ||
                !body.path("inAppEnabled").isBoolean() || !body.path("wecomEnabled").isBoolean()) {
            throw new IllegalArgumentException("渠道偏好必须是布尔值");
        }
        return new NoticePreferenceUpdateRequest(body.get("inAppEnabled").booleanValue(),body.get("wecomEnabled").booleanValue());
    }
}
