package com.fms.asset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.List;

public record FixedAssetLabelRequest(
    @NotBlank String tenantCode,
    @NotEmpty List<@NotNull @Positive Long> assetIds,
    @NotBlank @Pattern(regexp = "BARCODE|QR", message = "标签样式仅支持条码或二维码") String style,
    @Pattern(regexp = "SINGLE|A4", message = "标签版式仅支持单张或 A4") String layout
) {
    public FixedAssetLabelRequest(String tenantCode, List<Long> assetIds, String style) {
        this(tenantCode, assetIds, style, null);
    }
}
