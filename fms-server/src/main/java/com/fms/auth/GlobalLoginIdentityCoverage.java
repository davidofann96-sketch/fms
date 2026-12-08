package com.fms.auth;

import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 全局登录身份来源覆盖；仅原迁移证明可以建立KNOWN，普通创建只能维护已有状态。 */
public final class GlobalLoginIdentityCoverage {
    static final String WRITER_CONTRACT = "GLOBAL_LOGIN_V1";
    private GlobalLoginIdentityCoverage() { }

    static void requireKnown(Connection connection) {
        State state = read(connection, false);
        if (!"KNOWN".equals(state.coverage())) throw unavailable();
    }

    /** 用户创建能力和原主会话决定范围；不接受调用方提供的主体或覆盖状态。 */
    public static NewIdentity beginUserCreate(TenantTableRouteService.UserManageScope scope,
            SqlSessionTemplate sessions, byte[] username, byte[] phone, byte[] email) {
        if (scope == null || sessions == null || username == null) throw unavailable();
        scope.checkCurrentAction();
        scope.requireSourceSession(sessions);
        scope.beforeSql();
        try {
            TenantTableRouteService.UserManageScope.requireForCredentialCreateSql(scope);
            return new NewIdentity(sessions, scope.getTenantId(), scope, null, username, phone, email);
        } finally { scope.afterSql(); }
    }

    static NewIdentity beginProvisioning(TenantService.ProvisioningContext scope, SqlSessionTemplate sessions) {
        if (scope == null || sessions == null) throw unavailable();
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null) throw unavailable();
        scope.requireMapperSource(environment.getDataSource());
        scope.assertBound(sessions.getConnection());
        return new NewIdentity(sessions, scope.getTenantId(), null, scope,
            LoginIdentityKeys.username(scope.tenantCode() + "_admin"), null, null);
    }

    /** 新装初管只在全部身份来源为空并锁定固定行时建立首次覆盖。 */
    static FreshInstallation beginFreshInstallation(Connection connection,
            PrimaryTransactionContexts.CurrentTransaction original, javax.sql.DataSource source) {
        if (connection == null || original == null || source == null) throw unavailable();
        original.assertBound(connection);
        State state = read(connection, true);
        if ("UNKNOWN".equals(state.coverage()) && state.generation() != 0
            || state.generation() == Long.MAX_VALUE) throw unavailable();
        var empty = GlobalLoginIdentityMigration.plan(connection);
        if (empty.identityCount() != 0 || empty.proposedCount() != 0 || empty.unresolvedCount() != 0) throw unavailable();
        return new FreshInstallation(connection, original, source, state);
    }

    static final class FreshInstallation implements AutoCloseable {
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final javax.sql.DataSource source;
        private final ConnectionHolder holder;
        private final State before;
        private final Thread owner = Thread.currentThread();
        private boolean completed, qualificationRecorded, suspended;
        private long completedUserId;
        private FreshInstallation(Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
                javax.sql.DataSource source, State before) {
            this.connection = connection; this.original = original; this.source = source;
            this.before = before;
            Object resource = TransactionSynchronizationManager.getResource(source);
            if (!(resource instanceof ConnectionHolder current) || current.getConnection() != connection
                || !current.isSynchronizedWithTransaction() || !TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) throw unavailable();
            this.holder = current;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void suspend() { suspended = true; }
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || suspended || !completed || !qualificationRecorded || owner != Thread.currentThread()
                        || TransactionSynchronizationManager.getResource(source) != holder
                        || holder.getConnection() != connection) throw unavailable();
                }
            });
        }
        void complete(long userId) {
            if (completed || userId <= 0 || suspended || owner != Thread.currentThread()) throw unavailable();
            original.assertBound(connection);
            byte[] administrator = "system_admin".getBytes(StandardCharsets.US_ASCII);
            try (var statement = connection.prepareStatement("SELECT u.login_username,u.login_phone_key,u.login_email_key,"
                    + "u.login_normalization_version,p.username,p.enabled,p.deleted,h.coverage_state,h.history_count "
                    + "FROM platform_identity_user u JOIN platform_identity_profile p ON p.user_id=u.user_id "
                    + "JOIN identity_password_history h ON h.user_id=u.user_id WHERE u.user_id=? FOR UPDATE")) {
                statement.setLong(1, userId);
                try (var rows = statement.executeQuery()) {
                    if (!rows.next() || !Arrays.equals(administrator, rows.getBytes(1)) || rows.getBytes(2) != null
                        || rows.getBytes(3) != null || !LoginIdentityKeys.CURRENT_VERSION.equals(rows.getString(4))
                        || !Arrays.equals(administrator, rows.getBytes(5)) || rows.getInt(6) != 1 || rows.wasNull()
                        || rows.getInt(7) != 0 || rows.wasNull() || !"KNOWN".equals(rows.getString(8))
                        || rows.getInt(9) != 0 || rows.wasNull() || rows.next() || rows.getWarnings() != null
                        || statement.getWarnings() != null) throw unavailable();
                }
            } catch (SQLException failure) { throw unavailable(); }
            var plan = GlobalLoginIdentityMigration.plan(connection);
            if (plan.identityCount() != 1 || plan.proposedCount() != 0 || plan.unresolvedCount() != 0) throw unavailable();
            boolean firstCoverage = "UNKNOWN".equals(before.coverage());
            String sql = firstCoverage
                ? "UPDATE global_login_identity_coverage SET coverage_state='KNOWN',generation=1,"
                    + "writer_contract=?,source_batch_digest=? WHERE id=1 AND BINARY coverage_state=BINARY 'UNKNOWN' "
                    + "AND generation=0 AND writer_contract IS NULL AND source_batch_digest IS NULL"
                : "UPDATE global_login_identity_coverage SET generation=generation+1 WHERE id=1 "
                    + "AND BINARY coverage_state=BINARY 'KNOWN' AND generation=?";
            try (var statement = connection.prepareStatement(sql)) {
                if (firstCoverage) {
                    statement.setString(1, WRITER_CONTRACT); statement.setString(2, plan.currentDigest());
                } else statement.setLong(1, before.generation());
                if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw unavailable();
            } catch (SQLException failure) { throw unavailable(); }
            State current = read(connection, false);
            if (!"KNOWN".equals(current.coverage()) || current.generation() != before.generation() + 1
                || !(firstCoverage ? plan.currentDigest() : before.digest()).equals(current.digest())) throw unavailable();
            original.assertBound(connection);
            completedUserId = userId;
            completed = true;
        }
        void requireEmptyBeforeCreation(Connection expected) {
            if (completed || suspended || owner != Thread.currentThread() || expected != connection) throw unavailable();
            original.assertBound(connection);
            var empty = GlobalLoginIdentityMigration.plan(connection);
            if (empty.identityCount() != 0 || empty.proposedCount() != 0 || empty.unresolvedCount() != 0) throw unavailable();
        }
        long requireCreatedPublicIdentity(Connection expected) {
            if (!completed || qualificationRecorded || suspended || owner != Thread.currentThread() || expected != connection
                || completedUserId <= 0) throw unavailable();
            original.assertBound(connection);
            return completedUserId;
        }
        void confirmPublicQualification(Connection expected) {
            requireCreatedPublicIdentity(expected);
            qualificationRecorded = true;
        }
        @Override public void close() { /* 未完成时提交检查仍有效。 */ }
        @Override public String toString() { return "新装全局身份覆盖范围"; }
    }

    /** 创建事实完成前即登记提交检查，防止异常被吞后留下未维护的覆盖。 */
    public static final class NewIdentity implements AutoCloseable {
        private final SqlSessionTemplate sessions;
        private final Connection connection;
        private final javax.sql.DataSource source;
        private final ConnectionHolder holder;
        private final Thread owner = Thread.currentThread();
        private final long tenantId;
        private final byte[] username;
        private final byte[] phone;
        private final byte[] email;
        private final TenantTableRouteService.UserManageScope userScope;
        private final TenantService.ProvisioningContext provisioningScope;
        private final State before;
        private boolean completed, qualificationRecorded;
        private long completedUserId;
        private boolean suspended;
        private NewIdentity(SqlSessionTemplate sessions, Long tenantId,
                TenantTableRouteService.UserManageScope userScope, TenantService.ProvisioningContext provisioningScope,
                byte[] username, byte[] phone, byte[] email) {
            if (tenantId == null || tenantId <= 0 || (userScope == null) == (provisioningScope == null)) throw unavailable();
            if (username == null || !Arrays.equals(username,
                    LoginIdentityKeys.username(new String(username, StandardCharsets.US_ASCII)))) throw unavailable();
            this.sessions = sessions;
            this.connection = sessions.getConnection();
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)) {
                throw unavailable();
            }
            this.source = environment.getDataSource();
            Object resource = TransactionSynchronizationManager.getResource(source);
            if (!(resource instanceof ConnectionHolder current) || current.getConnection() != connection
                || !current.isSynchronizedWithTransaction() || !TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) throw unavailable();
            this.holder = current;
            this.tenantId = tenantId;
            this.username = username.clone();
            this.phone = phone == null ? null : phone.clone();
            this.email = email == null ? null : email.clone();
            if (this.phone != null && !Arrays.equals(this.phone,
                    LoginIdentityKeys.phone(new String(this.phone, StandardCharsets.US_ASCII)))) throw unavailable();
            if (this.email != null) {
                try {
                    String value = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(this.email)).toString();
                    if (!Arrays.equals(this.email, LoginIdentityKeys.email(value))) throw unavailable();
                } catch (java.nio.charset.CharacterCodingException | IllegalArgumentException failure) { throw unavailable(); }
            }
            this.userScope = userScope;
            this.provisioningScope = provisioningScope;
            try {
                if (connection.isClosed() || connection.getAutoCommit() || connection.isReadOnly()
                    || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) throw unavailable();
            } catch (SQLException failure) { throw unavailable(); }
            this.before = read(connection, true);
            requireAvailable("login_username", this.username);
            if (this.phone != null) requireAvailable("login_phone_key", this.phone);
            if (this.email != null) requireAvailable("login_email_key", this.email);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void suspend() { suspended = true; }
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || suspended || !completed || !qualificationRecorded || owner != Thread.currentThread()
                        || TransactionSynchronizationManager.getResource(source) != holder
                        || holder.getConnection() != connection) throw unavailable();
                }
            });
        }

        private void requireAvailable(String column, byte[] value) {
            if (!java.util.Set.of("login_username", "login_phone_key", "login_email_key").contains(column)) throw unavailable();
            try (var statement = connection.prepareStatement(
                    "SELECT user_id FROM platform_identity_user WHERE " + column + "=? LIMIT 2 FOR UPDATE")) {
                statement.setBytes(1, value);
                try (var rows = statement.executeQuery()) {
                    if (rows.next()) {
                        if (userScope != null) throw new com.fms.common.exception.BusinessException(
                            3202, "认证身份标识已存在", org.springframework.http.HttpStatus.CONFLICT);
                        throw unavailable();
                    }
                    if (rows.getWarnings() != null || statement.getWarnings() != null) throw unavailable();
                }
            } catch (SQLException failure) { throw unavailable(); }
        }

        /** 从原连接回读实际新身份和所属成员，再推进原覆盖代际；不能设置KNOWN。 */
        public void complete(long userId) {
            if (completed || userId <= 0) throw unavailable();
            requireBound();
            byte[] actualUsername = readCreatedIdentity(userId);
            if (!Arrays.equals(username, actualUsername)) throw unavailable();
            readCreatedMember(userId, actualUsername);
            requireBound();
            if (before.generation() == Long.MAX_VALUE) throw unavailable();
            credentialSql(() -> {
                try (var statement = connection.prepareStatement("UPDATE global_login_identity_coverage "
                        + "SET generation=generation+1 WHERE id=1 AND generation=? AND BINARY coverage_state=BINARY ?")) {
                    statement.setLong(1, before.generation()); statement.setString(2, before.coverage());
                    if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw unavailable();
                } catch (SQLException failure) { throw unavailable(); }
            });
            State after = read(connection, false);
            if (!before.sameExceptGeneration(after) || after.generation() != before.generation() + 1) throw unavailable();
            requireBound();
            completedUserId = userId;
            completed = true;
        }

        long createdUserId(Connection expected) {
            if (!completed || qualificationRecorded || expected != connection || completedUserId <= 0) throw unavailable();
            requireBound();
            return completedUserId;
        }
        long createdTenantId(Connection expected) { createdUserId(expected); return tenantId; }
        void confirmQualification(Connection expected) { createdUserId(expected); qualificationRecorded = true; }

        private byte[] readCreatedIdentity(long userId) {
            final byte[][] result = new byte[1][];
            credentialSql(() -> {
                try (var statement = connection.prepareStatement("SELECT login_username,login_phone_key,login_email_key,"
                        + "login_normalization_version FROM platform_identity_user WHERE user_id=? FOR UPDATE")) {
                    statement.setLong(1, userId);
                    try (var rows = statement.executeQuery()) {
                        if (!rows.next()) throw unavailable();
                        byte[] name = rows.getBytes(1), phone = rows.getBytes(2), email = rows.getBytes(3);
                        String version = rows.getString(4);
                        if (name == null || !Arrays.equals(this.phone, phone) || !Arrays.equals(this.email, email)
                            || !LoginIdentityKeys.CURRENT_VERSION.equals(version)
                            || rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw unavailable();
                        String text = new String(name, StandardCharsets.US_ASCII);
                        if (!Arrays.equals(name, LoginIdentityKeys.username(text))) throw unavailable();
                        result[0] = name;
                    }
                } catch (SQLException | IllegalArgumentException failure) { throw unavailable(); }
            });
            return result[0];
        }

        private void readCreatedMember(long userId, byte[] username) {
            memberSql(() -> {
                try (var statement = connection.prepareStatement("SELECT login_username,enabled,deleted "
                        + "FROM identity_tenant_member WHERE tenant_id=? AND user_id=? FOR UPDATE")) {
                    statement.setLong(1, tenantId); statement.setLong(2, userId);
                    try (var rows = statement.executeQuery()) {
                        if (!rows.next()) throw unavailable();
                        byte[] alias = rows.getBytes(1); int enabled = rows.getInt(2);
                        if (rows.wasNull() || enabled != 1) throw unavailable();
                        int deleted = rows.getInt(3);
                        if (rows.wasNull() || deleted != 0 || !Arrays.equals(username, alias)
                            || rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw unavailable();
                    }
                } catch (SQLException failure) { throw unavailable(); }
            });
        }

        private void credentialSql(Runnable sql) { scopedSql(sql, false); }
        private void memberSql(Runnable sql) { scopedSql(sql, true); }
        private void scopedSql(Runnable sql, boolean member) {
            requireBound();
            if (userScope == null) { sql.run(); requireBound(); return; }
            userScope.beforeSql();
            try {
                if (member) TenantTableRouteService.UserManageScope.requireForIdentitySql(userScope);
                else TenantTableRouteService.UserManageScope.requireForCredentialCreateSql(userScope);
                sql.run();
            } finally { userScope.afterSql(); }
            requireBound();
        }
        private void requireBound() {
            if (suspended || owner != Thread.currentThread() || TransactionSynchronizationManager.getResource(source) != holder
                || holder.getConnection() != connection || sessions.getConnection() != connection) throw unavailable();
            if (userScope != null) { userScope.checkCurrentAction(); userScope.requireSourceSession(sessions); }
            else { provisioningScope.requireMapperSource(source); provisioningScope.assertBound(connection); }
        }
        @Override public void close() { /* 未完成时提交检查仍有效。 */ }
        @Override public String toString() { return "全局身份创建覆盖范围"; }
    }

    static State read(Connection connection, boolean lock) {
        if (connection == null) throw unavailable();
        try (var statement = connection.prepareStatement("SELECT coverage_state,generation,writer_contract,source_batch_digest "
                + "FROM global_login_identity_coverage WHERE id=1" + (lock ? " FOR UPDATE" : ""));
             var rows = statement.executeQuery()) {
            if (!rows.next()) throw unavailable();
            String coverage = rows.getString(1); long generation = rows.getLong(2);
            if (rows.wasNull() || generation < 0) throw unavailable();
            String contract = rows.getString(3), digest = rows.getString(4);
            if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw unavailable();
            if ("UNKNOWN".equals(coverage)) {
                if (contract != null || digest != null) throw unavailable();
            } else if ("KNOWN".equals(coverage)) {
                if (generation <= 0 || !WRITER_CONTRACT.equals(contract) || digest == null
                    || !digest.matches("[A-F0-9]{64}")) throw unavailable();
            } else throw unavailable();
            return new State(coverage, generation, contract, digest);
        } catch (SQLException failure) { throw unavailable(); }
    }

    record State(String coverage, long generation, String contract, String digest) {
        boolean sameExceptGeneration(State other) {
            return other != null && java.util.Objects.equals(coverage, other.coverage)
                && java.util.Objects.equals(contract, other.contract) && java.util.Objects.equals(digest, other.digest);
        }
        @Override public String toString() { return "全局身份覆盖事实"; }
    }
    private static com.fms.tenant.TenantLifecycleFenceException unavailable() {
        return new com.fms.tenant.TenantLifecycleFenceException("全局身份来源覆盖不可核");
    }
}
