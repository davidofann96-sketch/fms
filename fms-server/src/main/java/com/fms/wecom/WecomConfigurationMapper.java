package com.fms.wecom;

import com.fms.tenant.TenantService;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import java.util.List;
import com.fms.wecom.WecomCurrentApplicationMapper.Value;
import com.fms.wecom.WecomCurrentApplicationMapper.ValueHandler;

/** 企微配置持久化；新建默认行只能消费正式创建事务能力。 */
@Mapper
public interface WecomConfigurationMapper {
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.wecomConfigTable}`
          (id,corp_id,agent_id,redirect_uri,application_reference,callback_reference,secret_ref,verification_secret_ref,
           enabled,auto_sync,first_scan_mode,verify_mode,jwt_expires_hours,refresh_expires_days,idle_timeout_hours,config_revision,schema_version)
        VALUES (1,NULL,NULL,NULL,NULL,NULL,NULL,NULL,0,0,'auto_create',NULL,24,90,4,1,'1')
        </script>
        """)
    int insertUnconfigured(@Param("context") TenantService.ProvisioningContext context);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.wecom.MyBatisWecomConfigurationPersistence@requireForMapper(binding)"/>
        SELECT id,corp_id,agent_id,redirect_uri,application_reference,callback_reference,secret_ref,verification_secret_ref,
               enabled,auto_sync,first_scan_mode,verify_mode,jwt_expires_hours,refresh_expires_days,idle_timeout_hours,
               config_revision,schema_version,source_identity_epoch
        FROM `${checked.table}` ORDER BY id LIMIT 2 ${checked.lockClause}
        </script>
        """)
    @ConstructorArgs({
        @Arg(column="id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="corp_id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="agent_id",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="redirect_uri",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="application_reference",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="callback_reference",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="secret_ref",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="verification_secret_ref",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="enabled",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="auto_sync",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="first_scan_mode",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="verify_mode",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="jwt_expires_hours",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="refresh_expires_days",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="idle_timeout_hours",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="config_revision",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="schema_version",javaType=Value.class,typeHandler=ValueHandler.class),
        @Arg(column="source_identity_epoch",javaType=Value.class,typeHandler=ValueHandler.class)})
    List<ConfigurationRow> lockConfiguration(@Param("binding") MyBatisWecomConfigurationPersistence.Binding binding);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.wecom.MyBatisWecomConfigurationPersistence@requireWriteForMapper(binding)"/>
        UPDATE `${checked.table}` SET
          corp_id=#{after.corpId,jdbcType=BLOB},agent_id=#{after.agentId,jdbcType=BLOB},
          redirect_uri=#{after.redirectUri,jdbcType=BLOB},
          application_reference=#{after.applicationReference,jdbcType=BLOB},callback_reference=#{after.callbackReference,jdbcType=BLOB},
          secret_ref=#{after.secretReference,jdbcType=BLOB},verification_secret_ref=#{after.verificationReference,jdbcType=BLOB},
          enabled=#{after.enabled,jdbcType=INTEGER},auto_sync=#{after.autoSync,jdbcType=INTEGER},
          first_scan_mode=#{after.firstScanMode,jdbcType=VARCHAR},verify_mode=#{after.verifyMode,jdbcType=VARCHAR},
          jwt_expires_hours=#{after.jwtHours,jdbcType=INTEGER},refresh_expires_days=#{after.refreshDays,jdbcType=INTEGER},
          idle_timeout_hours=#{after.idleHours,jdbcType=INTEGER},config_revision=#{after.revision,jdbcType=BIGINT},
          source_identity_epoch=#{after.sourceIdentityEpoch,jdbcType=BINARY}
        WHERE id=1 AND BINARY schema_version=BINARY '1' AND config_revision=#{before.revision,jdbcType=BIGINT}
          AND corp_id &lt;=> #{before.corpId,jdbcType=BLOB} AND agent_id &lt;=> #{before.agentId,jdbcType=BLOB}
          AND redirect_uri &lt;=> #{before.redirectUri,jdbcType=BLOB}
          AND application_reference &lt;=> #{before.applicationReference,jdbcType=BLOB}
          AND source_identity_epoch &lt;=> #{before.sourceIdentityEpoch,jdbcType=BINARY}
          AND callback_reference &lt;=> #{before.callbackReference,jdbcType=BLOB}
          AND secret_ref &lt;=> #{before.secretReference,jdbcType=BLOB}
          AND verification_secret_ref &lt;=> #{before.verificationReference,jdbcType=BLOB}
          AND enabled=#{before.enabled,jdbcType=INTEGER} AND auto_sync=#{before.autoSync,jdbcType=INTEGER}
          AND BINARY first_scan_mode &lt;=> BINARY #{before.firstScanMode,jdbcType=VARCHAR}
          AND BINARY verify_mode &lt;=> BINARY #{before.verifyMode,jdbcType=VARCHAR}
          AND jwt_expires_hours=#{before.jwtHours,jdbcType=INTEGER}
          AND refresh_expires_days=#{before.refreshDays,jdbcType=INTEGER} AND idle_timeout_hours=#{before.idleHours,jdbcType=INTEGER}
        </script>
        """)
    int compareAndSet(@Param("binding") MyBatisWecomConfigurationPersistence.Binding binding,
        @Param("before") SqlValues before,@Param("after") SqlValues after);

    record ConfigurationRow(Value id,Value corpId,Value agentId,Value redirectUri,Value applicationReference,Value callbackReference,
        Value secretReference,Value verificationReference,Value enabled,Value autoSync,Value firstScanMode,Value verifyMode,
        Value jwtHours,Value refreshDays,Value idleHours,Value revision,Value schema,Value sourceIdentityEpoch) {
        @Override public String toString(){return "ConfigurationRow[内部配置列来源]";}
    }
    record SqlValues(byte[] corpId,byte[] agentId,byte[] redirectUri,byte[] applicationReference,byte[] callbackReference,byte[] secretReference,
        byte[] verificationReference,int enabled,int autoSync,String firstScanMode,String verifyMode,int jwtHours,int refreshDays,
        int idleHours,long revision,byte[] sourceIdentityEpoch) {
        @com.fasterxml.jackson.annotation.JsonValue
        @Override public String toString(){return "SqlValues[内部配置绑定参数]";}
    }
}
