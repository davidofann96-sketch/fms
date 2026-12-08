package com.fms.user;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record UserStatusRequest(@NotNull Boolean enabled,
    @Pattern(regexp = "[1-9][0-9]{0,18}") String expectedMemberRevision) {
    public UserStatusRequest(Boolean enabled) {
        this(enabled, null);
    }

    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void rejectUnknownField(String name, com.fasterxml.jackson.databind.JsonNode ignored) {
        throw new IllegalArgumentException("成员状态操作包含不允许的字段");
    }
}
