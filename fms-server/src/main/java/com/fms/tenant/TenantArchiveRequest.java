package com.fms.tenant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TenantArchiveRequest(
    @NotBlank(message = "请输入归档口令")
    @Size(min = 12, max = 128, message = "归档口令长度为 12-128 位")
    String password
) {}
