package com.fms.tenant;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 固定创建源中的企微配置声明；不是已安装结构、身份或写入授权证明。 */
public final class TenantWecomConfigurationSource {
    private static final Set<String> COLUMNS=Set.of("id","corp_id","agent_id","redirect_uri","application_reference","source_identity_epoch","callback_reference",
        "secret_ref","verification_secret_ref","enabled","auto_sync","first_scan_mode","verify_mode","jwt_expires_hours",
        "refresh_expires_days","idle_timeout_hours","config_revision","schema_version","create_time","update_time");
    private TenantWecomConfigurationSource() {}

    public static TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor requireDeclared(
            TenantTableGroupProvisioner owner,String tenantCode,String catalogSha256) {
        TenantCodeValidator.requireValid(tenantCode);
        require(!"system".equalsIgnoreCase(tenantCode) && owner!=null && catalogSha256!=null
            && catalogSha256.matches("[A-Fa-f0-9]{64}") && catalogSha256.equals(owner.currentCatalogSha256()));
        var tables=owner.fixedEnterpriseTables(tenantCode,catalogSha256);
        require(tables!=null);
        var matching=tables.stream().filter(t -> t!=null && "wecom_config".equals(t.logicalName())).toList();
        require(matching.size()==1);
        var table=matching.getFirst();
        require((tenantCode.toLowerCase(Locale.ROOT)+"_wecom_config").equals(table.physicalName())
            && TenantTableDefinitionSources.WECOM_CONFIGURATION_CURRENT.equals(table.definitionFile())
            && catalogSha256.equals(table.catalogSha256()) && table.definitionSha256()!=null
            && table.definitionSha256().matches("[A-Fa-f0-9]{64}") && table.columns()!=null
            && table.columns().size()==COLUMNS.size() && table.columns().stream().allMatch(Objects::nonNull)
            && table.columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name).collect(Collectors.toSet()).equals(COLUMNS)
            && catalogSha256.equals(owner.currentCatalogSha256()));
        return table;
    }
    private static void require(boolean valid) {
        if(!valid)throw new TenantLifecycleFenceException("企业创建源缺少已核定的企微配置声明");
    }
}
