package com.fms.auth;

import com.fms.tenant.TenantCreateRequest;
import com.fms.tenant.TenantService;
import java.util.Objects;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** 在原企业创建事务内建立公共身份、本企成员和管理员资料，不签发创建权限。 */
@Service
public final class RelationalTenantUserProvisioner implements TenantUserProvisioner {
    private final OneTimePasswordGenerator passwordGenerator;
    private final PasswordEncoder passwordEncoder;
    private final PublicIdentityAuthenticationMapper identities;
    private final TenantMemberIdentityMapper members;
    private final TenantUserWriteMapper users;
    private org.mybatis.spring.SqlSessionTemplate historySessions;
    private javax.sql.DataSource historySource;
    private PrimaryTransactionContexts qualificationContexts;
    private IdentityQualificationState qualifications;

    public RelationalTenantUserProvisioner(OneTimePasswordGenerator passwordGenerator,
        PasswordEncoder passwordEncoder, PublicIdentityAuthenticationMapper identities,
        TenantMemberIdentityMapper members, TenantUserWriteMapper users) {
        this.passwordGenerator = Objects.requireNonNull(passwordGenerator);
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder);
        this.identities = Objects.requireNonNull(identities);
        this.members = Objects.requireNonNull(members);
        this.users = Objects.requireNonNull(users);
    }

    @org.springframework.beans.factory.annotation.Autowired
    void configurePasswordHistory(org.mybatis.spring.SqlSessionTemplate sessions, javax.sql.DataSource source,
            PrimaryTransactionContexts contexts) {
        this.historySessions = Objects.requireNonNull(sessions);
        this.historySource = Objects.requireNonNull(source);
        this.qualificationContexts = Objects.requireNonNull(contexts);
        this.qualifications = new IdentityQualificationState(contexts);
    }

    @Override
    public TenantAdminCredential provisionTenantAdmin(TenantCreateRequest request) {
        throw new IllegalStateException("企业管理员创建必须使用当前企业创建能力");
    }

    @Override
    public TenantAdminCredential provisionTenantAdmin(TenantCreateRequest request,
        TenantService.ProvisioningContext context) {
        if (request == null || context == null) {
            throw new IllegalArgumentException("企业创建请求与能力不能为空");
        }
        context.requireTenantCode(request.tenantCode());
        if (historySessions == null || historySource == null || qualificationContexts == null || qualifications == null)
            throw new IllegalStateException("初始凭据历史或资格能力未配置");
        context.requireMapperSource(historySource);
        var environment = historySessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        Object resource = org.springframework.transaction.support.TransactionSynchronizationManager.getResource(historySource);
        if (!(resource instanceof org.springframework.jdbc.datasource.ConnectionHolder holder)) {
            throw new IllegalStateException("初始凭据事务不可核");
        }
        var connection = holder.getConnection();
        if (environment == null || environment.getDataSource() != historySource
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || historySessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || historySessions.getConnection() != connection) throw new IllegalStateException("初始凭据事务不可核");
        context.assertBound(connection);
        var historyWritten = new java.util.concurrent.atomic.AtomicBoolean();
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !historyWritten.get()) throw new IllegalStateException("初始凭据历史未完成");
                    context.assertBound(connection);
                }
            });
        try (var original = qualificationContexts.requireCurrent();
             var window = qualifications.lockFreshProvisioning(connection, original, context, historySessions);
             var coverage = GlobalLoginIdentityCoverage.beginProvisioning(context, historySessions)) {
            String initialPassword = passwordGenerator.generate();
            if (initialPassword == null || initialPassword.isBlank()) {
                throw new IllegalStateException("企业管理员初始凭据生成失败");
            }
            String passwordHash;
            try { passwordHash = passwordEncoder.encode(initialPassword); }
            catch (RuntimeException failure) { throw new IllegalStateException("企业管理员凭据编码不可核"); }
            if (passwordHash == null || passwordHash.isBlank()) {
                throw new IllegalStateException("企业管理员凭据编码失败");
            }
            ProvisioningIdentityInsertRow row = new ProvisioningIdentityInsertRow(context, passwordHash);
            if (insertIdentity(context, connection, row) != 1 || row.getUserId() == null || row.getUserId() <= 0) {
                throw new IllegalStateException("企业管理员公共身份创建失败");
            }
            initializePasswordHistory(context, connection, row.getUserId(), passwordHash);
            historyWritten.set(true);
            // 管理员资料与创建回执须使用同一姓名规则，避免严格的身份读回在提交前失败。
            TenantAdminIdentityInsertFacts facts = new TenantAdminIdentityInsertFacts(
                context, row.getUserId(), request.initialAdministratorRealName(), "company_admin");
            if (historySessions.getConnection() != connection || historySessions.getMapper(TenantMemberIdentityMapper.class)
                    .insertForProvisioning(context, facts) != 1) {
                throw new IllegalStateException("企业管理员成员关系创建失败");
            }
            context.assertBound(connection);
            if (historySessions.getConnection() != connection || historySessions.getMapper(TenantUserWriteMapper.class)
                    .insertProvisionedAdministrator(context, facts) != 1) {
                throw new IllegalStateException("企业管理员资料创建失败");
            }
            context.assertBound(connection);
            coverage.complete(row.getUserId());
            window.recordCreatedIdentity(coverage);
            return new TenantAdminCredential(request.tenantCode() + "_admin", initialPassword, row.getUserId());
        }
    }

    private static int insertIdentity(TenantService.ProvisioningContext context, java.sql.Connection connection,
        ProvisioningIdentityInsertRow row) {
        String sql = "INSERT INTO platform_identity_user (password_hash,force_change_password,password_changed_at_iso,"
            + "login_fail_count,locked_until_iso,default_tenant_code,login_username,login_normalization_version) "
            + "VALUES (?,1,NULL,0,NULL,?,?,?)";
        try (var statement = connection.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            row.requireContext(context); context.assertBound(connection);
            statement.setString(1, row.getPasswordHash()); statement.setString(2, context.tenantCode());
            statement.setBytes(3, row.getLoginUsername()); statement.setString(4, row.getLoginNormalizationVersion());
            int changed = statement.executeUpdate();
            if (changed != 1 || statement.getWarnings() != null) throw new IllegalStateException();
            try (var keys = statement.getGeneratedKeys()) {
                if (!keys.next()) throw new IllegalStateException();
                long userId = keys.getLong(1);
                if (keys.wasNull() || userId <= 0 || keys.next() || keys.getWarnings() != null) throw new IllegalStateException();
                row.setUserId(userId);
            }
            context.assertBound(connection);
            return changed;
        } catch (java.sql.SQLException | RuntimeException failure) {
            throw new IllegalStateException("企业管理员公共身份创建不可核");
        }
    }

    private static void initializePasswordHistory(TenantService.ProvisioningContext context,
        java.sql.Connection connection, long userId, String expectedHash) {
        String sql = "INSERT INTO identity_password_history (user_id,coverage_state,history_count,current_hash,"
            + "history_1,history_2,history_3,history_4,history_5) "
            + "SELECT user_id,'KNOWN',0,password_hash,NULL,NULL,NULL,NULL,NULL FROM platform_identity_user "
            + "WHERE user_id=? AND BINARY password_hash=BINARY ?";
        try (var statement = connection.prepareStatement(sql)) {
            context.assertBound(connection);
            statement.setLong(1, userId); statement.setString(2, expectedHash);
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw new IllegalStateException();
            context.assertBound(connection);
        } catch (java.sql.SQLException | RuntimeException failure) {
            throw new IllegalStateException("初始凭据历史创建不可核");
        }
    }
}
