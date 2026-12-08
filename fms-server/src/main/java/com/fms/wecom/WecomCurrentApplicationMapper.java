package com.fms.wecom;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/** 当前应用的显式锁读；列值保留原JDBC类型，不让自动转换制造合法事实。 */
@Mapper
public interface WecomCurrentApplicationMapper {
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT tenant_code_key FROM fms_tenant_code_lock WHERE tenant_code_key=#{key,jdbcType=VARCHAR} LIMIT 2 LOCK IN SHARE MODE")
    @ConstructorArgs(@Arg(column="tenant_code_key",javaType=Value.class,typeHandler=ValueHandler.class))
    List<CodeRow> lockCode(@Param("key") String key);

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT f.fence_key,f.tenant_id AS fence_id,f.tenant_code AS fence_code,f.status AS fence_status,
               r.tenant_id AS registry_id,r.tenant_code AS registry_code,r.retired_at,
               (SELECT COUNT(*) FROM fms_tenant_identity_registry a
                WHERE a.tenant_code=f.tenant_code AND a.retired_at IS NULL) AS active_identity_count
        FROM fms_tenant_lifecycle_fence f
        LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id=f.tenant_id
        WHERE f.fence_key=#{key,jdbcType=VARCHAR} LIMIT 2 LOCK IN SHARE MODE
        """)
    @ConstructorArgs({
        @Arg(column="fence_key",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="fence_id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="fence_code",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="fence_status",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="registry_id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="registry_code",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="retired_at",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="active_identity_count",javaType=Value.class,typeHandler=ValueHandler.class)})
    List<LifecycleRow> lockLifecycle(@Param("key") String key);

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT id,tenant_code,status FROM tenant WHERE id=#{id,jdbcType=BIGINT} LIMIT 2")
    @ConstructorArgs({
        @Arg(column="id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="tenant_code",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="status",javaType=Value.class,typeHandler=ValueHandler.class)})
    List<DirectoryRow> directory(@Param("id") long id);

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT id,schema_version,config_json FROM `${binding.configTable}` ORDER BY id LIMIT 2 LOCK IN SHARE MODE")
    @ConstructorArgs({
        @Arg(column="id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="schema_version",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="config_json",javaType=Value.class,typeHandler=ValueHandler.class)})
    List<ModuleRow> lockModules(@Param("binding") JdbcWecomCurrentApplications.TableBinding binding);

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT id,schema_version,corp_id,agent_id,application_reference,source_identity_epoch,callback_reference,secret_ref,enabled,config_revision,jwt_expires_hours,refresh_expires_days,idle_timeout_hours FROM `${binding.wecomTable}` ORDER BY id LIMIT 2 LOCK IN SHARE MODE")
    @ConstructorArgs({
        @Arg(column="id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="schema_version",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="corp_id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="agent_id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="application_reference",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="source_identity_epoch",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="callback_reference",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="secret_ref",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="enabled",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="config_revision",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="jwt_expires_hours",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="refresh_expires_days",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="idle_timeout_hours",javaType=Value.class,typeHandler=ValueHandler.class)})
    List<ApplicationRow> lockApplication(@Param("binding") JdbcWecomCurrentApplications.TableBinding binding);

    /** 仅首次验证原来源使用；秘密引用不进入公开接口或日志。 */
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT id,schema_version,first_scan_mode,verify_mode,verification_secret_ref FROM `${binding.wecomTable}` ORDER BY id LIMIT 2 LOCK IN SHARE MODE")
    @ConstructorArgs({
        @Arg(column="id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="schema_version",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="first_scan_mode",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="verify_mode",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="verification_secret_ref",javaType=Value.class,typeHandler=ValueHandler.class)})
    List<FirstScanRow> lockFirstScan(@Param("binding") JdbcWecomCurrentApplications.TableBinding binding);

    /** 原会话来源核验仅锁读对应非秘密原始字段，不读取当前配置修订或秘密引用。 */
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT id,schema_version,corp_id,agent_id,application_reference,source_identity_epoch FROM `${binding.wecomTable}` ORDER BY id LIMIT 2 LOCK IN SHARE MODE")
    @ConstructorArgs({
        @Arg(column="id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="schema_version",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="corp_id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="agent_id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="application_reference",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="source_identity_epoch",javaType=Value.class,typeHandler=ValueHandler.class)})
    List<SessionSourceRow> lockSessionSource(@Param("binding") JdbcWecomCurrentApplications.TableBinding binding);

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$WecomStatusReadScope@requireModulesForSql(scope)\"/>"
        + " SELECT id,schema_version,config_json FROM `${checked.configTable}` ORDER BY id LIMIT 2 LOCK IN SHARE MODE</script>")
    @ConstructorArgs({@Arg(column="id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="schema_version",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="config_json",javaType=Value.class,typeHandler=ValueHandler.class)})
    List<ModuleRow> lockSynchronizationModules(@Param("scope") com.fms.tenant.TenantTableRouteService.WecomStatusReadScope scope);

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$WecomStatusReadScope@requireApplicationForSql(scope)\"/>"
        + " SELECT id,schema_version,enabled FROM `${checked.wecomTable}` ORDER BY id LIMIT 2 LOCK IN SHARE MODE</script>")
    @ConstructorArgs({@Arg(column="id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="schema_version",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="enabled",javaType=Value.class,typeHandler=ValueHandler.class)})
    List<EnabledRow> lockSynchronizationApplication(@Param("scope") com.fms.tenant.TenantTableRouteService.WecomStatusReadScope scope);

    record CodeRow(Value key) {}
    record LifecycleRow(Value key, Value fenceId, Value fenceCode, Value status, Value registryId,
                        Value registryCode, Value retiredAt, Value activeIdentityCount) {}
    record DirectoryRow(Value id, Value code, Value status) {}
    record ModuleRow(Value id, Value schema, Value json) {}
    record EnabledRow(Value id, Value schema, Value enabled) {}
    record SessionSourceRow(Value id, Value schema, Value corpId, Value agentId, Value applicationReference, Value sourceIdentityEpoch) {}
    record ApplicationRow(Value id, Value schema, Value corpId, Value agentId, Value applicationReference, Value sourceIdentityEpoch,
                          Value callbackReference, Value secretReference, Value enabled, Value revision,
                          Value jwtExpiresHours,Value refreshExpiresDays,Value idleTimeoutHours) {}
    record FirstScanRow(Value id, Value schema, Value firstScanMode, Value verifyMode, Value verificationReference) {}

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record Value(int sqlType, String typeName, Object value) {
        @Override public String toString() { return "Value[内部配置来源]"; }
    }

    final class ValueHandler extends BaseTypeHandler<Value> {
        @Override public Value getNullableResult(ResultSet result, String name) throws SQLException {
            return getNullableResult(result,result.findColumn(name));
        }
        @Override public Value getNullableResult(ResultSet result, int index) throws SQLException {
            if (!WecomCurrentApplicationWarnings.isGuarded(result) || result.getMetaData()==null || result.getWarnings()!=null || result.getStatement()==null
                    || result.getStatement().getWarnings()!=null) throw invalid();
            int type = result.getMetaData().getColumnType(index);
            String typeName = result.getMetaData().getColumnTypeName(index);
            Object value = switch (type) {
                case Types.BLOB, Types.LONGVARBINARY, Types.VARBINARY, Types.BINARY -> result.getBytes(index);
                default -> result.getObject(index);
            };
            if (result.getWarnings()!=null || result.getStatement().getWarnings()!=null) throw invalid();
            return new Value(type,typeName,value);
        }
        @Override public Value getNullableResult(CallableStatement statement, int index) throws SQLException { throw invalid(); }
        @Override public void setNonNullParameter(PreparedStatement statement, int index, Value value, JdbcType type) throws SQLException { throw invalid(); }
        private static SQLException invalid() { return new SQLException("当前应用来源不可用"); }
    }
}
