package com.fms.user;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import java.util.List;

public record UserUpdateRequest(
    @NotBlank String realName,
    String phone,
    String email,
    @NotEmpty List<String> roleCodes,
    @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String expectedMemberRevision
) {
    public UserUpdateRequest(String realName, String phone, String email, List<String> roleCodes) {
        this(realName, phone, email, roleCodes, null);
    }

    @JsonAnySetter
    public void rejectUnknownField(String name, JsonNode ignored) {
        throw new IllegalArgumentException("成员编辑包含不允许的字段");
    }

    @Override public String toString() { return "UserUpdateRequest[企业成员资料已隐藏]"; }
}
