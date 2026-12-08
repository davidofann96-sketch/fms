package com.fms.auth;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LocalDateTimeTypeHandler;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 固定公共认证事实查询；本身不建立认证主体或企业读取范围。 */
@Mapper
interface PublicIdentityAuthenticationMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT EXISTS(SELECT 1 FROM platform_identity_user WHERE login_username IS NULL "
        + "OR login_normalization_version IS NULL "
        + "OR BINARY login_normalization_version NOT IN (BINARY 'U1P1', BINARY 'U1P1E1') LIMIT 1)")
    Integer hasUnresolvedGlobalIdentity();

    /** U1P1 且邮箱键为 NULL 只表示未登记邮箱键，不给旧身份补发 E1 资格。 */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT EXISTS(SELECT 1 FROM platform_identity_user WHERE login_normalization_version IS NULL "
        + "OR BINARY login_normalization_version NOT IN (BINARY 'U1P1', BINARY 'U1P1E1') "
        + "OR (BINARY login_normalization_version=BINARY 'U1P1' AND login_email_key IS NOT NULL) LIMIT 1)")
    Integer hasUnresolvedGlobalEmail();

    /** 只读全局认证键事实；命中不代表密码或企业资格已验证。 */
    record GlobalLoginCandidate(Long userId, byte[] username, byte[] matchedKey, String normalizationVersion) {
        public GlobalLoginCandidate {
            if (userId == null || userId <= 0 || username == null || username.length == 0 || username.length > 256
                || matchedKey == null || matchedKey.length == 0 || matchedKey.length > 2048) {
                throw new IllegalArgumentException("全局登录身份事实无效");
            }
            username = username.clone();
            matchedKey = matchedKey.clone();
        }
        @Override public byte[] username() { return username.clone(); }
        @Override public byte[] matchedKey() { return matchedKey.clone(); }
        @Override public String toString() { return "GlobalLoginCandidate[身份事实已隐藏]"; }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "login_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "matched_key", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "login_normalization_version", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("SELECT user_id, login_username, login_username AS matched_key, login_normalization_version "
        + "FROM platform_identity_user WHERE login_username=#{key,jdbcType=VARBINARY} LIMIT 2")
    List<GlobalLoginCandidate> selectGlobalUsername(@Param("key") byte[] key);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "login_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "matched_key", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "login_normalization_version", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("SELECT user_id, login_username, login_phone_key AS matched_key, login_normalization_version "
        + "FROM platform_identity_user WHERE login_phone_key=#{key,jdbcType=VARBINARY} LIMIT 2")
    List<GlobalLoginCandidate> selectGlobalPhone(@Param("key") byte[] key);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "login_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "matched_key", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "login_normalization_version", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("SELECT user_id, login_username, login_email_key AS matched_key, login_normalization_version "
        + "FROM platform_identity_user WHERE login_email_key=#{key,jdbcType=VARBINARY} LIMIT 2")
    List<GlobalLoginCandidate> selectGlobalEmail(@Param("key") byte[] key);

    /** 锁内重核原公共身份的全部认证键；NULL保留为缺失或未知，不从企业资料补值。 */
    record GlobalLoginKeys(Long userId, byte[] username, byte[] phone, byte[] email, String normalizationVersion) {
        public GlobalLoginKeys {
            if (userId == null || userId <= 0) throw new IllegalArgumentException("全局身份编号无效");
            username = username == null ? null : username.clone();
            phone = phone == null ? null : phone.clone();
            email = email == null ? null : email.clone();
        }
        @Override public byte[] username() { return username == null ? null : username.clone(); }
        @Override public byte[] phone() { return phone == null ? null : phone.clone(); }
        @Override public byte[] email() { return email == null ? null : email.clone(); }
        @Override public String toString() { return "GlobalLoginKeys[身份事实已隐藏]"; }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "login_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "login_phone_key", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "login_email_key", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "login_normalization_version", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("SELECT user_id, login_username, login_phone_key, login_email_key, login_normalization_version "
        + "FROM platform_identity_user WHERE user_id=#{userId,jdbcType=BIGINT} FOR UPDATE")
    GlobalLoginKeys lockGlobalLoginKeys(@Param("userId") Long userId);

    record PublicLoginChallenge(byte[] challengeId, Long userId, byte[] username, String credentialVersion,
        String issuedAtIso, String expiresAtIso, String state, Long revision) {
        public PublicLoginChallenge {
            if (challengeId == null || challengeId.length != 16 || userId == null || userId <= 0
                || username == null || username.length == 0 || username.length > 256
                || issuedAtIso == null || expiresAtIso == null || state == null || revision == null || revision < 0) {
                throw new IllegalArgumentException("公共身份选企能力事实无效");
            }
            challengeId = challengeId.clone();
            username = username.clone();
        }
        @Override public byte[] challengeId() { return challengeId.clone(); }
        @Override public byte[] username() { return username.clone(); }
        @Override public String toString() { return "PublicLoginChallenge[身份事实已隐藏]"; }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("INSERT INTO public_login_challenge (challenge_id,user_id,username,credential_version,issued_at_iso,expires_at_iso,state,revision) "
        + "VALUES (#{row.challengeId,jdbcType=BINARY},#{row.userId,jdbcType=BIGINT},#{row.username,jdbcType=VARBINARY},"
        + "#{row.credentialVersion,jdbcType=VARCHAR},#{row.issuedAtIso,jdbcType=VARCHAR},"
        + "#{row.expiresAtIso,jdbcType=VARCHAR},'OPEN',0)")
    int insertPublicLoginChallenge(@Param("row") PublicLoginChallenge row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "challenge_id", javaType = byte[].class, jdbcType = JdbcType.BINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "credential_version", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "issued_at_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "expires_at_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "state", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @Select("SELECT challenge_id,user_id,username,credential_version,issued_at_iso,expires_at_iso,state,revision "
        + "FROM public_login_challenge WHERE challenge_id=#{id,jdbcType=BINARY} FOR UPDATE")
    PublicLoginChallenge lockPublicLoginChallenge(@Param("id") byte[] id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("UPDATE public_login_challenge SET state='CONSUMED',revision=revision+1 "
        + "WHERE challenge_id=#{id,jdbcType=BINARY} AND user_id=#{userId,jdbcType=BIGINT} AND state='OPEN' AND revision=0")
    int consumePublicLoginChallenge(@Param("id") byte[] id, @Param("userId") Long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("UPDATE public_login_challenge SET state='REVOKED',revision=revision+1 "
        + "WHERE challenge_id=#{id,jdbcType=BINARY} AND user_id=#{userId,jdbcType=BIGINT} AND state='OPEN' AND revision=0")
    int revokePublicLoginChallenge(@Param("id") byte[] id, @Param("userId") Long userId);


    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.userId")
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO platform_identity_user
          (password_hash, force_change_password, password_changed_at_iso,
           login_fail_count, locked_until_iso, default_tenant_code, login_username, login_normalization_version)
        VALUES (#{row.passwordHash,jdbcType=LONGVARCHAR}, 1, NULL, 0, NULL,
                #{checkedContext.tenantCode,jdbcType=VARCHAR}, #{row.loginUsername,jdbcType=VARBINARY},
                #{row.loginNormalizationVersion,jdbcType=VARCHAR})
        </script>
        """)
    int insertProvisioningIdentitySql(@Param("context") com.fms.tenant.TenantService.ProvisioningContext context,
        @Param("row") ProvisioningIdentityInsertRow row);

    default int insertProvisioningIdentity(com.fms.tenant.TenantService.ProvisioningContext context,
        ProvisioningIdentityInsertRow row) {
        if (row == null) throw new IllegalArgumentException("管理员公共身份缺失");
        row.requireContext(context);
        return insertProvisioningIdentitySql(context, row);
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    @Select("""
        SELECT tenant_id, enabled, deleted
        FROM identity_tenant_member
        WHERE user_id=#{userId,jdbcType=BIGINT}
        ORDER BY tenant_id
        """)
    List<IdentityTenantMembershipRow> selectTenantMemberships(@Param("userId") Long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT m.tenant_id
        FROM identity_tenant_member m
        JOIN tenant t ON t.id=m.tenant_id
        WHERE m.user_id=#{userId,jdbcType=BIGINT} AND m.enabled=1 AND m.deleted=0
          AND BINARY t.tenant_code=BINARY #{tenantCode,jdbcType=VARCHAR}
        """)
    Long selectActiveLoginMembershipTenantId(@Param("userId") long userId, @Param("tenantCode") String tenantCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "login_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class)
    })
    @Select("SELECT tenant_id,user_id,login_username,enabled,deleted FROM identity_tenant_member "
        + "WHERE tenant_id=#{tenantId,jdbcType=BIGINT} AND user_id=#{userId,jdbcType=BIGINT} FOR UPDATE")
    TenantLoginCandidateRow lockMemberById(@Param("tenantId") Long tenantId, @Param("userId") Long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "default_tenant_code", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "force_change_password", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "password_changed_at_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "login_fail_count", javaType = Integer.class, jdbcType = JdbcType.INTEGER,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "locked_until_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "login_lock_revision", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "create_time", javaType = LocalDateTime.class, jdbcType = JdbcType.TIMESTAMP,
            typeHandler = LocalDateTimeTypeHandler.class),
        @Arg(column = "update_time", javaType = LocalDateTime.class, jdbcType = JdbcType.TIMESTAMP,
            typeHandler = LocalDateTimeTypeHandler.class)
    })
    @Select("""
        SELECT user_id, default_tenant_code, force_change_password,
               password_changed_at_iso, login_fail_count, locked_until_iso,
               login_lock_revision, create_time, update_time
        FROM platform_identity_user
        WHERE user_id = #{userId,jdbcType=BIGINT}
        FOR UPDATE
        """)
    PublicIdentitySecurityStateRow lockSecurityState(@Param("userId") Long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "default_tenant_code", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "force_change_password", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "password_changed_at_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "login_fail_count", javaType = Integer.class, jdbcType = JdbcType.INTEGER,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "locked_until_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "login_lock_revision", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "create_time", javaType = LocalDateTime.class, jdbcType = JdbcType.TIMESTAMP,
            typeHandler = LocalDateTimeTypeHandler.class),
        @Arg(column = "update_time", javaType = LocalDateTime.class, jdbcType = JdbcType.TIMESTAMP,
            typeHandler = LocalDateTimeTypeHandler.class)
    })
    @Select("""
        SELECT user_id, default_tenant_code, force_change_password,
               password_changed_at_iso, login_fail_count, locked_until_iso,
               login_lock_revision, create_time, update_time
        FROM platform_identity_user
        WHERE user_id = #{userId,jdbcType=BIGINT}
        """)
    PublicIdentitySecurityStateRow selectSecurityState(@Param("userId") Long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE platform_identity_user
        SET login_lock_revision=CASE WHEN login_fail_count <> #{loginFailCount,jdbcType=INTEGER}
                OR NOT (BINARY locked_until_iso <=> BINARY #{lockedUntilIso,jdbcType=VARCHAR})
                THEN login_lock_revision+1 ELSE login_lock_revision END,
            login_fail_count=#{loginFailCount,jdbcType=INTEGER},
            locked_until_iso=#{lockedUntilIso,jdbcType=VARCHAR},
            update_time=CURRENT_TIMESTAMP
        WHERE user_id=#{userId,jdbcType=BIGINT}
        """)
    int recordPasswordFailure(@Param("userId") Long userId,
        @Param("loginFailCount") Integer loginFailCount,
        @Param("lockedUntilIso") String lockedUntilIso);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE platform_identity_user
        SET login_lock_revision=CASE WHEN login_fail_count <> 0 OR locked_until_iso IS NOT NULL
                THEN login_lock_revision+1 ELSE login_lock_revision END,
            login_fail_count=0,
            locked_until_iso=NULL,
            update_time=CURRENT_TIMESTAMP
        WHERE user_id=#{userId,jdbcType=BIGINT}
        """)
    int recordLoginSuccess(@Param("userId") Long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE platform_identity_user
        SET login_lock_revision=CASE WHEN NOT (BINARY locked_until_iso <=> BINARY #{lockedUntilIso,jdbcType=VARCHAR})
                THEN login_lock_revision+1 ELSE login_lock_revision END,
            locked_until_iso=#{lockedUntilIso,jdbcType=VARCHAR},
            update_time=CURRENT_TIMESTAMP
        WHERE user_id=#{userId,jdbcType=BIGINT}
        """)
    int extendLockUntil(@Param("userId") Long userId, @Param("lockedUntilIso") String lockedUntilIso);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE platform_identity_user
        SET password_hash=#{passwordHash,jdbcType=LONGVARCHAR},
            force_change_password=0,
            password_changed_at_iso=#{passwordChangedAtIso,jdbcType=VARCHAR},
            login_lock_revision=CASE WHEN login_fail_count <> 0 OR locked_until_iso IS NOT NULL
                THEN login_lock_revision+1 ELSE login_lock_revision END,
            login_fail_count=0,
            locked_until_iso=NULL,
            update_time=CURRENT_TIMESTAMP
        WHERE user_id=#{userId,jdbcType=BIGINT}
        """)
    int changePassword(@Param("userId") Long userId,
        @Param("passwordHash") String passwordHash,
        @Param("passwordChangedAtIso") String passwordChangedAtIso);
}
