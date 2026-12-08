package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.Optional;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

@Mapper
interface AssetDepreciationSettingMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_depreciation_setting'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_depreciation_setting'))"/>
        SELECT setting_id AS settingId, is_enabled AS isEnabled, changed_at_iso AS changedAtIso
        FROM `${table}` WHERE setting_id=1
        </script>
        """)
    @Results(id = "assetDepreciationSettingColumns")
    @ConstructorArgs({
        @Arg(column = "settingId", javaType = Integer.class),
        @Arg(column = "isEnabled", javaType = Integer.class),
        @Arg(column = "changedAtIso", javaType = String.class)
    })
    AssetDepreciationSettingRow selectRawSetting(@Param("scope") AssetBusinessScope scope);

    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_depreciation_setting'), @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_depreciation_setting'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_depreciation_setting'))"/>
        INSERT INTO `${table}` (setting_id, is_enabled, changed_at_iso)
        VALUES (1, #{row.isEnabled,jdbcType=INTEGER}, #{row.changedAtIso,jdbcType=VARCHAR})
        ON DUPLICATE KEY UPDATE is_enabled=VALUES(is_enabled), changed_at_iso=VALUES(changed_at_iso)
        </script>
        """)
    int upsertRawSetting(@Param("scope") AssetBusinessScope scope,
        @Param("row") AssetDepreciationSettingRow row);

    default Optional<AssetDepreciationAutoSetting> findSetting(AssetBusinessScope scope) {
        requireScope(scope);
        scope.beforeSql();
        AssetDepreciationSettingRow row = selectRawSetting(scope);
        scope.afterSql();
        return Optional.ofNullable(row).map(value -> value.toSetting(scope.getTenantCode()));
    }

    default AssetDepreciationAutoSetting saveSetting(AssetBusinessScope scope,
        AssetDepreciationAutoSetting setting) {
        requireScope(scope);
        if (setting == null || !scope.getTenantCode().equals(setting.tenantCode())) {
            throw invalidScope();
        }
        AssetDepreciationSettingRow row = AssetDepreciationSettingRow.from(setting);
        scope.beforeSql();
        int affected = upsertRawSetting(scope, row);
        scope.afterSql();
        if (affected != 1 && affected != 2) throw invalidScope();
        Optional<AssetDepreciationAutoSetting> stored = findSetting(scope);
        if (stored.isEmpty() || !setting.equals(stored.get())) {
            throw invalidScope();
        }
        return stored.get();
    }

    private static void requireScope(AssetBusinessScope scope) {
        if (scope == null) throw invalidScope();
    }

    private static TenantLifecycleFenceException invalidScope() {
        return new TenantLifecycleFenceException("自动折旧设置作用域或持久化结果无效");
    }
}
