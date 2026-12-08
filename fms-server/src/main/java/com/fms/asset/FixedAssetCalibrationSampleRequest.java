package com.fms.asset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 临时样张设置。本请求不保存共享校准，也不签发正式输出资格。 */
public record FixedAssetCalibrationSampleRequest(
    @NotBlank String tenantCode,
    @Pattern(regexp = "BARCODE|QR") String style,
    @Pattern(regexp = "SINGLE|A4") String layout,
    String scaleX,
    String scaleY,
    String offsetXmm,
    String offsetYmm,
    String templateId,
    String templateVersionId
) {
    public FixedAssetCalibrationSampleRequest(String tenantCode, String style, String layout, String scaleX,
        String scaleY, String offsetXmm, String offsetYmm) {
        this(tenantCode, style, layout, scaleX, scaleY, offsetXmm, offsetYmm, null, null);
    }
}
