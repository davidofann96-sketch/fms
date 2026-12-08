package com.fms.employee;

import com.fms.tenant.TenantTableRouteService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 普通同步固定数据访问准备；尚未切换员工Service或首次登录的数据权威。 */
@Mapper
interface EmployeeSynchronizationMapper {
    String COLUMNS = "id,wx_user_id,real_name,phone,email,department_id,department_name,position_name,user_id,status,original_last_sync_at_iso,association_status,association_value_code,association_checked_at_iso";

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT " + COLUMNS + " FROM `${access.employeeLockTable}` WHERE id=#{employeeId,jdbcType=BIGINT} FOR UPDATE")
    @Results(id = "employeeFacts")
    @ConstructorArgs({
        @Arg(name = "employeeId", column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "wxUserId", column = "wx_user_id", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "realName", column = "real_name", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "phone", column = "phone", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "email", column = "email", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "departmentId", column = "department_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "departmentName", column = "department_name", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "positionName", column = "position_name", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "userId", column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "status", column = "status", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "originalLastSyncAtIso", column = "original_last_sync_at_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "associationStatus", column = "association_status", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "associationValueCode", column = "association_value_code", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "associationCheckedAtIso", column = "association_checked_at_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    EmployeeRow lockById(@Param("access") EmployeeSynchronizationAccessService.Access access,
        @Param("employeeId") Long employeeId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedWxUserId\" value=\"@com.fms.employee.EmployeeSynchronizationMapper$WxIdentity@requireWxUserId(wxUserId)\"/>"
        + " SELECT " + COLUMNS + " FROM `${access.employeeLockTable}`"
        + " WHERE BINARY wx_user_id=BINARY #{checkedWxUserId,jdbcType=VARCHAR} FOR UPDATE</script>")
    @ResultMap("employeeFacts")
    EmployeeRow lockByWxUserId(@Param("access") EmployeeSynchronizationAccessService.Access access,
        @Param("wxUserId") String wxUserId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.tenant.TenantTableRouteService$EmployeeListReadScope@requireForSql(scope)\"/>"
        + " <bind name=\"owner\" value=\"checkedScope.employeeOwnerId\"/>"
        + " SELECT " + COLUMNS + " FROM `${checkedScope.employeeTable}`"
        + " <if test=\"owner != null\">WHERE user_id=#{owner}</if> ORDER BY id</script>")
    @ResultMap("employeeFacts")
    List<EmployeeRow> selectCurrentEmployees(@Param("scope") TenantTableRouteService.EmployeeListReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.tenant.TenantTableRouteService$EmployeeListReadScope@requireForSql(scope)\"/>"
        + " SELECT id FROM `${checkedScope.employeeTable}` WHERE user_id=#{checkedScope.actorUserId} ORDER BY id LIMIT 2</script>")
    List<Long> selectOwnEmployeeIds(@Param("scope") TenantTableRouteService.EmployeeListReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.tenant.TenantTableRouteService$EmployeeListReadScope@requireForSql(scope)\"/>"
        + " <bind name=\"owner\" value=\"checkedScope.employeeOwnerId\"/>"
        + " SELECT id, user_id, association_value_code, real_name FROM `${checkedScope.employeeTable}`"
        + " WHERE BINARY association_status='VERIFIED' AND BINARY association_value_code IN"
        + " <foreach collection=\"codes\" item=\"code\" open=\"(\" separator=\",\" close=\")\">BINARY #{code}</foreach>"
        + " <if test=\"owner != null\">AND user_id=#{owner}</if> ORDER BY id</script>")
    @ConstructorArgs({@Arg(column = "id", javaType = Long.class), @Arg(column = "user_id", javaType = Long.class),
        @Arg(column = "association_value_code", javaType = String.class), @Arg(column = "real_name", javaType = String.class)})
    List<EmployeeAuxiliaryNameRow> selectVerifiedAuxiliaryEmployees(@Param("scope") TenantTableRouteService.EmployeeListReadScope scope,
        @Param("codes") List<String> codes);

    record EmployeeAuxiliaryNameRow(Long employeeId, Long userId, String valueCode, String realName) { }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT MAX(id) FROM `${access.employeeIdAllocationTable}`")
    Long findMaximumId(@Param("access") EmployeeSynchronizationAccessService.Access access);

    @Options(useGeneratedKeys = false, useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${access.employeeInsertTable}`
        (id,wx_user_id,real_name,phone,email,department_id,department_name,position_name,user_id,status,
         original_last_sync_at_iso,association_status,association_value_code,association_checked_at_iso)
        VALUES (#{row.employeeId,jdbcType=BIGINT},#{row.wxUserId,jdbcType=VARCHAR},
                #{row.realName,jdbcType=VARCHAR},#{row.phone,jdbcType=VARCHAR},#{row.email,jdbcType=VARCHAR},
                #{row.departmentId,jdbcType=BIGINT},#{row.departmentName,jdbcType=VARCHAR},#{row.positionName,jdbcType=VARCHAR},
                #{row.userId,jdbcType=BIGINT},#{row.status,jdbcType=TINYINT},#{row.originalLastSyncAtIso,jdbcType=VARCHAR},
                #{row.associationStatus,jdbcType=VARCHAR},#{row.associationValueCode,jdbcType=VARCHAR},
                #{row.associationCheckedAtIso,jdbcType=VARCHAR})
        """)
    int insertEmployee(@Param("access") EmployeeSynchronizationAccessService.Access access, @Param("row") EmployeeRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${access.employeeUpdateTable}` SET real_name=#{row.realName,jdbcType=VARCHAR},
            phone=#{row.phone,jdbcType=VARCHAR},email=#{row.email,jdbcType=VARCHAR},department_id=#{row.departmentId,jdbcType=BIGINT},
            department_name=#{row.departmentName,jdbcType=VARCHAR},position_name=#{row.positionName,jdbcType=VARCHAR},
            user_id=#{row.userId,jdbcType=BIGINT},status=#{row.status,jdbcType=TINYINT},
            original_last_sync_at_iso=#{row.originalLastSyncAtIso,jdbcType=VARCHAR},
            association_status=#{row.associationStatus,jdbcType=VARCHAR},association_value_code=#{row.associationValueCode,jdbcType=VARCHAR},
            association_checked_at_iso=#{row.associationCheckedAtIso,jdbcType=VARCHAR}
        WHERE id=#{row.employeeId,jdbcType=BIGINT} AND BINARY wx_user_id <=> BINARY #{row.wxUserId,jdbcType=VARCHAR}
        """)
    int updateEmployee(@Param("access") EmployeeSynchronizationAccessService.Access access, @Param("row") EmployeeRow row);

    final class WxIdentity {
        private WxIdentity() { }

        public static String requireWxUserId(String value) {
            if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > 64
                || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
                throw new IllegalArgumentException("企微锁行标识必须是非空白且不超过64个字符的有效UTF-8原标识");
            }
            return value;
        }
    }
}
