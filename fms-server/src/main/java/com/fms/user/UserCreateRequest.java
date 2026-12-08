package com.fms.user;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public record UserCreateRequest(
    @NotBlank String username,
    @NotBlank String realName,
    @Pattern(regexp = "(?:[0-9]{11})?") String phone,
    @Email @Size(max = 256) String email,
    @NotEmpty List<String> roleCodes,
    String loginPhone,
    String loginEmail
) {
    public UserCreateRequest(String username, String realName, String phone, String email, List<String> roleCodes) {
        this(username, realName, phone, email, roleCodes, null, null);
    }
    @Override public String toString() { return "UserCreateRequest[身份与联系方式已隐藏]"; }
}
