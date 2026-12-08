package com.fms.printtemplate;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record PrintTemplatePreviewRequest(
    @NotBlank String tenantCode,
    @NotBlank String templateCode,
    @NotEmpty List<Long> voucherIds
) {
}
