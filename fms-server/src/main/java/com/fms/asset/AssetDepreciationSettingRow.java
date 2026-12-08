package com.fms.asset;

/** 已保存的企业自动折旧开关；不把缺行转换为已保存的默认设置。 */
public record AssetDepreciationSettingRow(Integer settingId, Integer isEnabled, String changedAtIso) {
    public AssetDepreciationSettingRow {
        AssetStateRowValues.singleId(settingId);
        AssetStateRowValues.flag(isEnabled);
        AssetStateRowValues.time(changedAtIso);
    }

    static AssetDepreciationSettingRow from(AssetDepreciationAutoSetting source) {
        if (source == null) { throw new IllegalArgumentException("开关来源不能缺失"); }
        return new AssetDepreciationSettingRow(1, source.enabled() ? 1 : 0,
            AssetStateRowValues.encodeTime(source.updatedAt()));
    }

    AssetDepreciationAutoSetting toSetting(String trustedTenantCode) {
        AssetStateRowValues.nonBlank(trustedTenantCode, "可信企业编码");
        return new AssetDepreciationAutoSetting(trustedTenantCode, isEnabled == 1,
            AssetStateRowValues.time(changedAtIso));
    }
}
