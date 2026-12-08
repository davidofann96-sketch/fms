package com.fms.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 显式启用的新装平台初始身份；不迁移、不覆盖或修复已有身份。 */
@Component
@ConditionalOnProperty(prefix = "fms.platform.initialization", name = "enabled", havingValue = "true")
final class PlatformAdministratorInitialization implements ApplicationRunner {
    private static final byte[] NAME = "system_admin".getBytes(StandardCharsets.US_ASCII);
    private final PrimaryTransactionContexts contexts;
    private final DataSource source;
    private final IdentityQualificationState qualifications;
    private final PasswordEncoder encoder;
    private final Environment environment;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    PlatformAdministratorInitialization(PrimaryTransactionContexts contexts, DataSource source,
        PasswordEncoder encoder, Environment environment,
        ObjectMapper json, PlatformTransactionManager manager) {
        this.contexts = java.util.Objects.requireNonNull(contexts);
        this.source = java.util.Objects.requireNonNull(source);
        this.qualifications = new IdentityQualificationState(contexts);
        this.encoder = java.util.Objects.requireNonNull(encoder);
        this.environment = java.util.Objects.requireNonNull(environment);
        this.json = java.util.Objects.requireNonNull(json);
        this.transaction = new TransactionTemplate(java.util.Objects.requireNonNull(manager));
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override public void run(ApplicationArguments ignored) {
        String pipeName = environment.getProperty("FMS_TEST_PLATFORM_INITIALIZATION_PIPE");
        try (var input = pipeName == null ? null : new TestPasswordInput(pipeName)) {
            String configuredPassword = environment.getProperty("fms.platform.initialization.initial-password");
            if (input != null && (!environment.acceptsProfiles(Profiles.of("test")) || configuredPassword != null))
                throw new IllegalStateException();
            String hash = input == null ? encodePassword(configuredPassword) : null;
            Boolean complete = contexts.execute(transaction, status -> initialize(hash, input));
            if (!Boolean.TRUE.equals(complete)) throw new IllegalStateException();
            if (input != null) input.confirmCommit();
        } catch (RuntimeException | IOException failure) {
            // 不把安全输入、SQL参数、异常原文或提交未知结果写入日志。
            throw new IllegalStateException("平台初始身份未完成或不可核");
        }
    }

    private String encodePassword(CharSequence supplied) {
        if (supplied == null || supplied.length() < 8 || supplied.chars().noneMatch(c -> c >= 'A' && c <= 'Z')
            || supplied.chars().noneMatch(c -> c >= 'a' && c <= 'z')
            || supplied.chars().noneMatch(c -> c >= '0' && c <= '9')) throw new IllegalStateException();
        String hash = encoder.encode(supplied);
        if (hash == null || hash.isBlank()) throw new IllegalStateException();
        return hash;
    }

    private final class TestPasswordInput implements AutoCloseable {
        private final Path pipe;
        private FileChannel channel;

        private TestPasswordInput(String name) {
            if (!name.matches("fms-test-platform-init-[a-f0-9]{32}")) throw new IllegalStateException();
            pipe = Path.of("\\\\.\\pipe\\" + name);
        }

        private String readHash() throws IOException {
            channel = FileChannel.open(pipe, StandardOpenOption.READ, StandardOpenOption.WRITE);
            var stream = Channels.newInputStream(channel);
            int length = stream.read();
            if (length < 8 || length > 72) throw new IOException();
            byte[] bytes = new byte[length];
            CharBuffer password = null;
            try {
                if (stream.readNBytes(bytes, 0, length) != length) throw new IOException();
                password = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
                if (password.chars().anyMatch(c -> c == 0)) throw new IOException();
                return encodePassword(password);
            } finally {
                if (password != null) Arrays.fill(password.array(), '\0');
                Arrays.fill(bytes, (byte) 0);
            }
        }

        private void confirmCommit() throws IOException {
            if (channel == null) throw new IOException();
            Channels.newOutputStream(channel).write(1);
        }

        @Override public void close() throws IOException {
            if (channel != null) channel.close();
        }
    }

    private Boolean initialize(String hash, TestPasswordInput input) {
        Connection connection = DataSourceUtils.getConnection(source);
        try (var original = contexts.requireCurrent()) {
            original.assertBound(connection);
            if (existingPlatformAdministrator(connection)) {
                if (input != null) throw new IllegalStateException();
                return Boolean.TRUE;
            }
            try (var coverage = GlobalLoginIdentityCoverage.beginFreshInstallation(connection, original, source)) {
                requireFreshIdentitySource(connection);
                qualifications.initializeFreshPublic(connection, original, coverage);
                try (var window = qualifications.lock(connection, original,
                        List.of(new IdentityQualificationState.LockRequest(IdentityQualificationState.Domain.publicIdentity(),
                            IdentityQualificationState.Mode.WRITE)))) {
                    requireFreshIdentitySource(connection);
                    // capture要求当前锚覆盖已核，不能把缺失或UNKNOWN当成新装证明。
                    window.capture(IdentityQualificationState.Domain.publicIdentity());
                    String initialHash = input == null ? hash : input.readHash();
                    long userId = insertIdentity(connection, initialHash);
                    insertHistory(connection, userId, initialHash);
                    insertProfile(connection, userId);
                    coverage.complete(userId);
                    window.recordCreatedPublicIdentity(coverage);
                    original.assertBound(connection);
                    return Boolean.TRUE;
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("平台初始身份事务不可核");
        } finally {
            DataSourceUtils.releaseConnection(connection, source);
        }
    }

    private static boolean existingPlatformAdministrator(Connection connection) throws java.sql.SQLException {
        String sql = "SELECT p.user_id,u.user_id FROM platform_identity_profile p "
            + "LEFT JOIN platform_identity_user u ON u.user_id=p.user_id AND u.login_username=? "
            + "WHERE p.username=? LIMIT 2 FOR UPDATE";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setBytes(1, NAME); statement.setBytes(2, NAME);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return false;
                long profile = rows.getLong(1); if (rows.wasNull() || profile <= 0) throw new IllegalStateException();
                long identity = rows.getLong(2);
                if (rows.wasNull() || identity != profile || rows.next() || rows.getWarnings() != null
                    || statement.getWarnings() != null) throw new IllegalStateException();
                return true;
            }
        }
    }

    private static void requireFreshIdentitySource(Connection connection) throws java.sql.SQLException {
        for (String table : List.of("platform_identity_user", "platform_identity_profile", "identity_tenant_member", "tenant",
                "platform_identity_audit", "identity_password_history", "identity_password_session", "public_login_challenge")) {
            // 固定表名列表只判断新装前置，不枚举或输出账号、凭据或其他资料。
            try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM " + table);
                 var rows = statement.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != 0 || rows.wasNull() || rows.next()
                    || rows.getWarnings() != null || statement.getWarnings() != null) throw new IllegalStateException();
            }
        }
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM identity_qualification_target "
                + "WHERE domain_kind=BINARY 'PUBLIC' AND domain_id=0"); var rows = statement.executeQuery()) {
            if (!rows.next() || rows.getLong(1) != 0 || rows.wasNull() || rows.next()
                || rows.getWarnings() != null || statement.getWarnings() != null) throw new IllegalStateException();
        }
        requireOptionalLegacySourceEmpty(connection, "fms_repository_state", true);
        requireOptionalLegacySourceEmpty(connection, "fms_audit_event", false);
    }

    private static void requireOptionalLegacySourceEmpty(Connection connection, String table, boolean identityNamespace)
        throws java.sql.SQLException {
        try (var metadata = connection.prepareStatement("SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema=DATABASE() AND BINARY table_name=BINARY ?")) {
            metadata.setString(1, table);
            try (var rows = metadata.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException();
                long count = rows.getLong(1);
                if (rows.wasNull() || count < 0 || count > 1 || rows.next()
                    || rows.getWarnings() != null || metadata.getWarnings() != null) throw new IllegalStateException();
                if (count == 0) return;
            }
        }
        String sql = identityNamespace
            ? "SELECT COUNT(*) FROM fms_repository_state WHERE BINARY state_namespace=BINARY 'auth-user'"
            : "SELECT COUNT(*) FROM fms_audit_event";
        try (var statement = connection.prepareStatement(sql); var rows = statement.executeQuery()) {
            if (!rows.next() || rows.getLong(1) != 0 || rows.wasNull() || rows.next()
                || rows.getWarnings() != null || statement.getWarnings() != null) throw new IllegalStateException();
        }
    }

    private static long insertIdentity(Connection connection, String hash) throws java.sql.SQLException {
        String sql = "INSERT INTO platform_identity_user (password_hash,force_change_password,password_changed_at_iso,"
            + "login_fail_count,locked_until_iso,default_tenant_code,login_username,login_normalization_version) "
            + "VALUES (?,0,?,0,NULL,NULL,?,?)";
        try (var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, hash); statement.setString(2, Instant.now().truncatedTo(ChronoUnit.MICROS).toString());
            statement.setBytes(3, NAME); statement.setString(4, LoginIdentityKeys.CURRENT_VERSION);
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw new IllegalStateException();
            try (var keys = statement.getGeneratedKeys()) {
                if (!keys.next()) throw new IllegalStateException();
                long result = keys.getLong(1);
                if (keys.wasNull() || result <= 0 || keys.next() || keys.getWarnings() != null) throw new IllegalStateException();
                return result;
            }
        }
    }

    private static void insertHistory(Connection connection, long userId, String hash) throws java.sql.SQLException {
        String sql = "INSERT INTO identity_password_history (user_id,coverage_state,history_count,current_hash,"
            + "history_1,history_2,history_3,history_4,history_5) "
            + "SELECT user_id,'KNOWN',0,password_hash,NULL,NULL,NULL,NULL,NULL FROM platform_identity_user "
            + "WHERE user_id=? AND BINARY password_hash=BINARY ?";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setLong(1, userId); statement.setString(2, hash);
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw new IllegalStateException();
        }
    }

    private void insertProfile(Connection connection, long userId) throws Exception {
        String sql = "INSERT INTO platform_identity_profile (user_id,username,real_name,phone,email,role_codes,"
            + "permissions,data_scope,enabled,deleted,created_by) VALUES (?,?,NULL,NULL,NULL,?,?,NULL,1,0,0)";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setLong(1, userId); statement.setBytes(2, NAME);
            statement.setString(3, json.writeValueAsString(List.of("system_admin")));
            statement.setString(4, json.writeValueAsString(PlatformAdministratorDefaults.PERMISSIONS));
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw new IllegalStateException();
        }
    }
}
