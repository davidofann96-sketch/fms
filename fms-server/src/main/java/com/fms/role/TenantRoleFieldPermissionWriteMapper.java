package com.fms.role;

import com.fms.tenant.TenantTableRouteService.RoleManageScope;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 仅原角色管理范围的字段规则，目标与修订由服务在锁内校验。 */
@Mapper
interface TenantRoleFieldPermissionWriteMapper {
    record Row(Long roleId, byte[] resource, byte[] field, String level, Long revision) {
        public Row {
            resource = resource == null ? null : resource.clone();
            field = field == null ? null : field.clone();
        }
        @Override public byte[] resource() { return resource == null ? null : resource.clone(); }
        @Override public byte[] field() { return field == null ? null : field.clone(); }
        @Override public String toString() { return "角色字段规则[内部]"; }
    }

    default List<Row> lockRules(RoleManageScope scope, long roleId) {
        return withSql(scope, () -> selectRules(scope, roleId));
    }

    default int createRule(RoleManageScope scope, long roleId, byte[] resource, byte[] field, String level) {
        return withSql(scope, () -> insertRule(scope, roleId, resource, field, level));
    }

    default int changeRule(RoleManageScope scope, long roleId, byte[] resource, byte[] field,
            String oldLevel, String nextLevel, long revision) {
        return withSql(scope, () -> updateRule(scope, roleId, resource, field, oldLevel, nextLevel, revision));
    }

    default int removeRules(RoleManageScope scope, long roleId) {
        return withSql(scope, () -> deleteRules(scope, roleId));
    }

    private static <T> T withSql(RoleManageScope scope, Supplier<T> operation) {
        if (scope == null) throw new IllegalStateException("角色字段管理范围缺失");
        scope.beforeSql();
        RoleManageScope.requireForSql(scope);
        try { return operation.get(); }
        finally { scope.afterSql(); }
    }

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
        SELECT role_id, resource_code, field_code, access_level, revision
        FROM `${scope.fieldPermissionTable}` WHERE role_id=#{roleId,jdbcType=BIGINT}
        ORDER BY resource_code,field_code FOR UPDATE
        </script>
        """)
    List<Row> selectRules(@Param("scope") RoleManageScope scope, @Param("roleId") long roleId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        INSERT INTO `${scope.fieldPermissionTable}` (role_id,resource_code,field_code,access_level,revision)
        VALUES (#{roleId,jdbcType=BIGINT},#{resource,jdbcType=VARBINARY},#{field,jdbcType=VARBINARY},
            #{level,jdbcType=VARCHAR},1)
        </script>
        """)
    int insertRule(@Param("scope") RoleManageScope scope, @Param("roleId") long roleId,
        @Param("resource") byte[] resource, @Param("field") byte[] field, @Param("level") String level);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        UPDATE `${scope.fieldPermissionTable}` SET access_level=#{next,jdbcType=VARCHAR},revision=revision+1
        WHERE role_id=#{roleId,jdbcType=BIGINT} AND resource_code=#{resource,jdbcType=VARBINARY}
          AND field_code=#{field,jdbcType=VARBINARY} AND BINARY access_level=BINARY #{old,jdbcType=VARCHAR}
          AND revision=#{revision,jdbcType=BIGINT}
        </script>
        """)
    int updateRule(@Param("scope") RoleManageScope scope, @Param("roleId") long roleId,
        @Param("resource") byte[] resource, @Param("field") byte[] field,
        @Param("old") String oldLevel, @Param("next") String nextLevel, @Param("revision") long revision);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        DELETE FROM `${scope.fieldPermissionTable}` WHERE role_id=#{roleId,jdbcType=BIGINT}
        </script>
        """)
    int deleteRules(@Param("scope") RoleManageScope scope, @Param("roleId") long roleId);
}
