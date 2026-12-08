package com.fms.tenant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record TenantDestructiveActionRequest(
    @NotBlank(message = "请确认归档校验值")
    @Pattern(regexp = "[0-9a-fA-F]{64}", message = "归档校验值格式错误")
    String archiveSha256
) {}
