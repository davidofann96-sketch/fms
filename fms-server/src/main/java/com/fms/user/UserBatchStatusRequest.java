package com.fms.user;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public record UserBatchStatusRequest(@NotNull Boolean enabled,
    @NotEmpty @Size(max = UserBatchStatusRequest.MAX_MEMBERS) @Valid List<Target> members) {

    static final int MAX_MEMBERS = 100;

    public record Target(@NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String userId,
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String expectedMemberRevision) {
        @JsonAnySetter
        public void rejectUnknownField(String name, JsonNode ignored) {
            throw new IllegalArgumentException("成员状态操作包含不允许的字段");
        }
    }

    @JsonAnySetter
    public void rejectUnknownField(String name, JsonNode ignored) {
        throw new IllegalArgumentException("成员状态操作包含不允许的字段");
    }
}
