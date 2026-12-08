package com.fms.tenant;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonIgnoreType;
import java.sql.Connection;
import java.util.Locale;

/** 仅由锁定目录窗口签发；表路由能力随原事务窗口失效。 */
@JsonIgnoreType
@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE, getterVisibility = JsonAutoDetect.Visibility.NONE,
    isGetterVisibility = JsonAutoDetect.Visibility.NONE, creatorVisibility = JsonAutoDetect.Visibility.NONE)
public final class TenantQueryTarget {
    private final TenantQueryService.ReadBinding binding;
    private final TenantQueryModels.DirectorySnapshot directory;
    private final String tablePrefix;

    private TenantQueryTarget(TenantQueryService.ReadBinding binding, TenantQueryModels.DirectorySnapshot directory) {
        this.binding = binding;
        this.directory = directory;
        this.tablePrefix = directory.tenantCode().toLowerCase(Locale.ROOT);
    }

    static TenantQueryTarget fromLocked(TenantQueryService.ReadBinding binding, TenantDirectoryRow row) {
        binding.requireCurrent();
        var directory = TenantQueryModels.DirectorySnapshot.fromLocked(row);
        binding.requireCurrent();
        return new TenantQueryTarget(binding, directory);
    }

    TenantQueryModels.MemberCountFact readMemberCount(TenantQueryService owner) {
        return binding.readMemberCount(owner, this);
    }

    TenantQueryModels.TenantConfiguration readConfiguration(TenantQuerySourceReader reader) {
        return binding.readConfiguration(reader, this);
    }

    TenantModuleAvailability.Snapshot readModuleSnapshot(TenantQuerySourceReader reader, TenantQueryModels.ModuleCode module,
            com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction) {
        return binding.readModuleSnapshot(reader, this, module, transaction);
    }

    void assertModuleConsumer(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer, Connection connection) {
        binding.assertModuleConsumer(consumer, connection);
    }

    void rejectModuleSnapshot() { binding.rejectModuleSnapshot(); }
    void rejectModuleUse() { binding.rejectModuleUse(); }

    TenantQueryModels.EditInput readEditInput(TenantQuerySourceReader reader) {
        return binding.readEditInput(reader, this);
    }

    TenantQueryModels.ConfigInput readConfigInput(TenantQuerySourceReader reader) {
        return binding.readConfigInput(reader, this);
    }

    TenantQueryModels.InitializationSummary readInitializationSummary(TenantQuerySourceReader reader) {
        return binding.readInitializationSummary(reader, this);
    }

    TenantQueryModels.AdministratorSummary readAdministrator(TenantQuerySourceReader reader, TenantQueryModels.InitializationSummary summary) {
        return binding.readAdministrator(reader, this, summary);
    }

    public static TenantQueryTarget require(TenantQueryTarget target) {
        if (target == null) throw new IllegalStateException("企业查询目标缺失");
        target.binding.requireCurrent();
        return target;
    }

    public void assertBound(Connection connection) { binding.assertBound(connection); }
    public Long getTenantId() { binding.requireCurrent(); return directory.id(); }
    public String getTenantCode() { binding.requireCurrent(); return directory.tenantCode(); }
    public String getConfigTable() { binding.requireCurrent(); return tablePrefix + "_tenant_config"; }
    public String getThemeConfigTable() { binding.requireThemeSource(); return getConfigTable(); }
    public String getInitializationTable() { binding.requireInitializationRead(); return tablePrefix + "_initialization_component"; }
    public String getInitializationSourceConfigTable() {
        binding.requireInitializationResultProjection();
        return getConfigTable();
    }
    public String getInitializationRetryConfigTable() {
        binding.requireInitializationRetryProjection();
        return getConfigTable();
    }
    public String getInitializationOperationConfigTable() {
        binding.requireInitializationOperationRead();
        return getConfigTable();
    }
    public String getInitializationOperationResultTable() {
        binding.requireInitializationOperationRead();
        return tablePrefix + "_initialization_component";
    }
    public String getUserTable() { binding.requirePlatformSource(); return tablePrefix + "_user"; }
    public TenantQueryModels.DirectorySnapshot getDirectory() { binding.requireCurrent(); return directory; }
}
