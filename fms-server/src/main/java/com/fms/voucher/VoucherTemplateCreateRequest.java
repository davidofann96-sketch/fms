package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;

public record VoucherTemplateCreateRequest(
    @NotBlank String tenantCode,
    @Min(VoucherPeriodInput.FIRST_YEAR) @Max(VoucherPeriodInput.LAST_YEAR)
    @JsonDeserialize(using = VoucherPeriodInput.class) int year,
    String versionCode,
    @NotBlank String templateName,
    @NotEmpty List<VoucherTemplateEntryRequest> entries,
    JsonNode templateId,
    JsonNode expectedVersionNo
) {
    public VoucherTemplateCreateRequest(String tenantCode, int year, String versionCode, String templateName,
        List<VoucherTemplateEntryRequest> entries) {
        this(tenantCode, year, versionCode, templateName, entries, null, null);
    }
}
