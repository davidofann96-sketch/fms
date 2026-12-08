package com.fms.fund;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 企业资金主档请求收据。主档命令在持有企业写锁的同一事务中读取、追加。 */
@Mapper
interface FundMasterReceiptMapper {
    record Row(byte[] requestCiphertext, Long expectedRevision, byte[] resourceType,
               long resourceId, long resultRevision, byte[] resultCiphertext, long auditEventId) {}

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT request_ciphertext, expected_revision, resource_type, resource_id,
               result_revision, result_ciphertext, audit_event_id
        FROM `${scope.getTable(access)}`
        WHERE actor_user_id = #{actor,jdbcType=BIGINT} AND action_code = #{action,jdbcType=VARBINARY}
          AND request_key = #{key,jdbcType=VARBINARY}
        FOR UPDATE
        """)
    @ConstructorArgs({
        @Arg(column = "request_ciphertext", javaType = byte[].class),
        @Arg(column = "expected_revision", javaType = Long.class),
        @Arg(column = "resource_type", javaType = byte[].class),
        @Arg(column = "resource_id", javaType = long.class),
        @Arg(column = "result_revision", javaType = long.class),
        @Arg(column = "result_ciphertext", javaType = byte[].class),
        @Arg(column = "audit_event_id", javaType = long.class)
    })
    Row find(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
             @Param("actor") long actor, @Param("action") byte[] action, @Param("key") byte[] key);

    @Insert("""
        INSERT INTO `${scope.getTable(access)}` (actor_user_id, action_code, request_key,
            request_ciphertext, expected_revision, resource_type, resource_id,
            result_revision, result_ciphertext, audit_event_id)
        VALUES (#{actor,jdbcType=BIGINT}, #{action,jdbcType=VARBINARY}, #{key,jdbcType=VARBINARY},
            #{row.requestCiphertext,jdbcType=LONGVARBINARY}, #{row.expectedRevision,jdbcType=BIGINT},
            #{row.resourceType,jdbcType=VARBINARY}, #{row.resourceId,jdbcType=BIGINT},
            #{row.resultRevision,jdbcType=BIGINT}, #{row.resultCiphertext,jdbcType=LONGVARBINARY},
            #{row.auditEventId,jdbcType=BIGINT})
        """)
    int insert(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
               @Param("actor") long actor, @Param("action") byte[] action, @Param("key") byte[] key,
               @Param("row") Row row);
}
