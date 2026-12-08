package com.fms.auth;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

@Mapper
public interface TenantRoleFieldPermissionFactsMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "role_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "resource_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "field_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "access_level", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.auth.CurrentTenantFieldPermissionReader$FieldRuleReadScope@require(scope)"/>
        SELECT role_id,resource_code,field_code,access_level,revision
        FROM `${checkedScope.tableName}`
        WHERE resource_code = #{checkedScope.resourceBytes,jdbcType=VARBINARY,typeHandler=org.apache.ibatis.type.ByteArrayTypeHandler}
          AND role_id IN
          <foreach collection="checkedScope.roleIds" item="roleId" open="(" separator="," close=")">
            #{roleId,jdbcType=BIGINT}
          </foreach>
          AND field_code IN
          <foreach collection="checkedScope.fieldBytes" item="fieldCode" open="(" separator="," close=")">
            #{fieldCode,jdbcType=VARBINARY,typeHandler=org.apache.ibatis.type.ByteArrayTypeHandler}
          </foreach>
        ORDER BY role_id,field_code
        FOR SHARE
        </script>
        """)
    List<TenantRoleFieldPermissionRow> selectCurrentRules(
        @Param("scope") CurrentTenantFieldPermissionReader.FieldRuleReadScope scope);
}
