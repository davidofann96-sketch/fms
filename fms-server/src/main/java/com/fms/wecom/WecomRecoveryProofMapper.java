package com.fms.wecom;

import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 公共安全域的一次性企微恢复证明，只依原事务读取及消费。 */
@Mapper
public interface WecomRecoveryProofMapper {
    @Select("""
        SELECT p.id,p.attempt_id,a.entry_reference
        FROM identity_password_recovery_verification p JOIN wecom_login_attempt a ON a.id=p.attempt_id
        WHERE p.token_verifier=#{verifier,jdbcType=VARBINARY} AND p.recovery_request_id=#{requestId}
          AND p.state='ISSUED' AND p.revision=1
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "id", javaType = byte[].class), @Arg(column = "attempt_id", javaType = byte[].class),
        @Arg(column = "entry_reference", javaType = byte[].class)})
    Reference find(@Param("verifier") byte[] verifier, @Param("requestId") long requestId);

    @Select("""
        SELECT attempt_id,recovery_request_id,recovery_request_revision,target_user_id,credential_version_iso,token_verifier,
               source_tenant_id,source_employee_id,source_wx_user_id,issued_at_iso,expires_at_iso,state,revision
        FROM identity_password_recovery_verification WHERE id=#{id,jdbcType=BINARY} FOR UPDATE
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "attempt_id", javaType = byte[].class), @Arg(column = "recovery_request_id", javaType = long.class),
        @Arg(column = "recovery_request_revision", javaType = long.class), @Arg(column = "target_user_id", javaType = long.class),
        @Arg(column = "credential_version_iso", javaType = String.class), @Arg(column = "token_verifier", javaType = byte[].class),
        @Arg(column = "source_tenant_id", javaType = long.class), @Arg(column = "source_employee_id", javaType = long.class),
        @Arg(column = "source_wx_user_id", javaType = byte[].class), @Arg(column = "issued_at_iso", javaType = String.class),
        @Arg(column = "expires_at_iso", javaType = String.class), @Arg(column = "state", javaType = String.class),
        @Arg(column = "revision", javaType = long.class)})
    Proof lock(@Param("id") byte[] id);

    @Insert("""
        INSERT INTO identity_password_recovery_verification
          (id,attempt_id,recovery_request_id,recovery_request_revision,target_user_id,credential_version_iso,token_verifier,
           source_tenant_id,source_employee_id,source_wx_user_id,issued_at_iso,expires_at_iso,state,revision)
        VALUES(#{id,jdbcType=BINARY},#{proof.attemptId,jdbcType=BINARY},#{proof.requestId},#{proof.requestRevision},
          #{proof.userId},#{proof.credentialVersion},#{proof.verifier,jdbcType=VARBINARY},#{proof.tenantId},#{proof.employeeId},
          #{proof.wxUserId,jdbcType=VARBINARY},#{proof.issuedAt},#{proof.expiresAt},'ISSUED',1)
        """)
    int insert(@Param("id") byte[] id, @Param("proof") Proof proof);

    @Update("""
        UPDATE identity_password_recovery_verification SET state='CONSUMED',revision=2
        WHERE id=#{id,jdbcType=BINARY} AND state='ISSUED' AND revision=1
        """)
    int consume(@Param("id") byte[] id);

    record Reference(byte[] id, byte[] attemptId, byte[] entryReference) {
        @Override public String toString() { return "恢复证明定位[内部]"; }
    }

    record Proof(byte[] attemptId, long requestId, long requestRevision, long userId, String credentialVersion,
                 byte[] verifier, long tenantId, long employeeId, byte[] wxUserId, String issuedAt, String expiresAt,
                 String state, long revision) {
        @Override public String toString() { return "恢复证明[安全事实已隐藏]"; }
    }
}
