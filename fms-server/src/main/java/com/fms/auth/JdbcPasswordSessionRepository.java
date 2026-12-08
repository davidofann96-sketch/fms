package com.fms.auth;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** 原主事务内的固定会话存储；不证明登录、成员、权限或当前凭据版本。 */
@Component
final class JdbcPasswordSessionRepository {
    private static final String COLUMNS = "session_id,user_id,owner_kind,tenant_id,tenant_code,access_hours,refresh_days,"
        + "idle_hours,platform_access_ms,platform_refresh_ms,credential_version,issued_at_iso,access_issued_at_iso,access_expires_at_iso,"
        + "refresh_expires_at_iso,last_activity_at_iso,refresh_generation,revision,state";
    private static final String INSERT = "INSERT INTO identity_password_session (" + COLUMNS
        + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
    private static final String LOCK = "SELECT " + COLUMNS
        + " FROM identity_password_session WHERE session_id=? FOR UPDATE";
    private static final String UPDATE = "UPDATE identity_password_session SET access_issued_at_iso=?,"
        + "access_expires_at_iso=?,last_activity_at_iso=?,refresh_generation=?,revision=?,state=? "
        + "WHERE session_id=? AND revision=? AND refresh_generation=? AND state='ACTIVE'";
    private final PrimaryTransactionContexts contexts;

    JdbcPasswordSessionRepository(PrimaryTransactionContexts contexts) {
        this.contexts = Objects.requireNonNull(contexts);
    }

    void insert(PasswordSessionState row) {
        if (row == null || row.revision() != 0 || row.refreshGeneration() != 0
            || row.state() != PasswordSessionState.State.ACTIVE) throw invalid();
        try (var bound = contexts.requireCurrent()) {
            Connection connection = connection(bound);
            var committed = requireSuccessfulCommit(connection);
            try {
                try (PreparedStatement sql = connection.prepareStatement(INSERT)) {
                    bindRow(sql, row);
                    if (sql.executeUpdate() != 1 || sql.getWarnings() != null) throw invalid();
                }
                if (!row.equals(readLocked(connection, row.sessionId()))) throw invalid();
                bound.assertBound(connection);
                committed.set(true);
            } catch (SQLException failure) { throw invalid(); }
        }
    }

    LockedSession lock(UUID sessionId) {
        if (sessionId == null || sessionId.equals(new UUID(0, 0))) throw invalid();
        var bound = contexts.requireCurrent();
        try {
            Connection connection = connection(bound);
            PasswordSessionState row = readLocked(connection, sessionId);
            bound.assertBound(connection);
            if (row != null) return new LockedSession(bound, connection, row);
            bound.close();
            return null;
        } catch (SQLException | RuntimeException failure) {
            bound.close();
            throw invalid();
        }
    }

    void update(LockedSession locked, PasswordSessionState after) {
        if (locked == null || after == null) throw invalid();
        PasswordSessionState before = locked.consume();
        if (!allowedTransition(before, after)) throw invalid();
        var committed = requireSuccessfulCommit(locked.connection);
        try {
            try (PreparedStatement sql = locked.connection.prepareStatement(UPDATE)) {
                sql.setString(1, after.accessIssuedAt().toString());
                sql.setString(2, after.accessExpiresAt().toString());
                sql.setString(3, after.lastActivityAt().toString());
                sql.setLong(4, after.refreshGeneration());
                sql.setLong(5, after.revision());
                sql.setString(6, after.state().name());
                sql.setBytes(7, uuidBytes(before.sessionId()));
                sql.setLong(8, before.revision());
                sql.setLong(9, before.refreshGeneration());
                if (sql.executeUpdate() != 1 || sql.getWarnings() != null) throw invalid();
            }
            if (!after.equals(readLocked(locked.connection, before.sessionId()))) throw invalid();
            locked.bound.assertBound(locked.connection);
            committed.set(true);
        } catch (SQLException failure) { throw invalid(); }
    }

    private static PasswordSessionState readLocked(Connection connection, UUID sessionId) throws SQLException {
        try (PreparedStatement sql = connection.prepareStatement(LOCK)) {
            sql.setBytes(1, uuidBytes(sessionId));
            try (ResultSet rows = sql.executeQuery()) {
                PasswordSessionState row = rows.next() ? read(rows) : null;
                if (row != null && (!sessionId.equals(row.sessionId()) || rows.next())) throw invalid();
                if (rows.getWarnings() != null || sql.getWarnings() != null) throw invalid();
                return row;
            }
        }
    }

    private static boolean allowedTransition(PasswordSessionState before, PasswordSessionState after) {
        try {
            if (before.state() != PasswordSessionState.State.ACTIVE || before.revision() == Long.MAX_VALUE
                || after.revision() != before.revision() + 1) return false;
            if (after.state() == PasswordSessionState.State.REVOKED) return after.equals(before.revoke());
            if (after.refreshGeneration() != before.refreshGeneration()) {
                return after.equals(before.refresh(after.accessIssuedAt(), before.refreshGeneration(), before.credentialVersion()));
            }
            return after.equals(before.activity(after.lastActivityAt()));
        } catch (RuntimeException invalid) { return false; }
    }

    private Connection connection(PrimaryTransactionContexts.CurrentTransaction bound) {
        Connection connection = CurrentTenantMemberReader.requireTransaction(contexts.dataSource()).getConnection();
        bound.assertBound(connection);
        return connection;
    }

    private java.util.concurrent.atomic.AtomicBoolean requireSuccessfulCommit(Connection connection) {
        var source = contexts.dataSource();
        var holder = CurrentTenantMemberReader.requireTransaction(source);
        if (holder.getConnection() != connection
            || org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw invalid();
        }
        var written = new java.util.concurrent.atomic.AtomicBoolean();
        Thread owner = Thread.currentThread();
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
                private boolean active = true;
                @Override public void suspend() { active = false; }
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !active || !written.get() || Thread.currentThread() != owner
                        || !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                        || !org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()
                        || org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source) != holder
                        || holder.getConnection() != connection
                        || org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations().stream()
                            .noneMatch(item -> item == this)) throw invalid();
                }
            });
        return written;
    }

    private static void bindRow(PreparedStatement sql, PasswordSessionState row) throws SQLException {
        sql.setBytes(1, uuidBytes(row.sessionId()));
        sql.setLong(2, row.userId());
        sql.setString(3, row.kind().name());
        if (row.tenantId() == null) sql.setNull(4, Types.BIGINT); else sql.setLong(4, row.tenantId());
        if (row.tenantCode() == null) sql.setNull(5, Types.VARBINARY);
        else sql.setBytes(5, row.tenantCode().getBytes(StandardCharsets.US_ASCII));
        nullableInteger(sql, 6, row.policy().accessHours());
        nullableInteger(sql, 7, row.policy().refreshDays());
        nullableInteger(sql, 8, row.policy().idleHours());
        nullableLong(sql, 9, row.policy().platformAccessMillis());
        nullableLong(sql, 10, row.policy().platformRefreshMillis());
        nullable(sql, 11, row.credentialVersion());
        sql.setString(12, row.issuedAt().toString());
        sql.setString(13, row.accessIssuedAt().toString());
        sql.setString(14, row.accessExpiresAt().toString());
        nullable(sql, 15, row.refreshExpiresAt() == null ? null : row.refreshExpiresAt().toString());
        sql.setString(16, row.lastActivityAt().toString());
        sql.setLong(17, row.refreshGeneration());
        sql.setLong(18, row.revision());
        sql.setString(19, row.state().name());
    }

    private static PasswordSessionState read(ResultSet row) throws SQLException {
        byte[] codeBytes = row.getBytes("tenant_code");
        String code = codeBytes == null ? null : new String(codeBytes, StandardCharsets.US_ASCII);
        if (codeBytes != null && !Arrays.equals(codeBytes, code.getBytes(StandardCharsets.US_ASCII))) throw invalid();
        long rawTenant = row.getLong("tenant_id");
        Long tenantId = row.wasNull() ? null : rawTenant;
        Integer access = nullableInteger(row, "access_hours"), refresh = nullableInteger(row, "refresh_days"),
            idle = nullableInteger(row, "idle_hours");
        Long platformAccess = nullableLong(row, "platform_access_ms"), platformRefresh = nullableLong(row, "platform_refresh_ms");
        var kind = PasswordSessionState.Kind.valueOf(row.getString("owner_kind"));
        return new PasswordSessionState(uuid(row.getBytes("session_id")), number(row, "user_id"),
            kind, tenantId, code, new PasswordSessionPolicy(kind, access, refresh, idle, platformAccess, platformRefresh),
            row.getString("credential_version"),
            instant(row.getString("issued_at_iso")), instant(row.getString("access_issued_at_iso")),
            instant(row.getString("access_expires_at_iso")), nullableInstant(row.getString("refresh_expires_at_iso")),
            instant(row.getString("last_activity_at_iso")), number(row, "refresh_generation"), number(row, "revision"),
            PasswordSessionState.State.valueOf(row.getString("state")));
    }

    private static Integer nullableInteger(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }
    private static Long nullableLong(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }
    private static long number(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        if (row.wasNull()) throw invalid();
        return value;
    }
    private static Instant instant(String value) {
        try {
            Instant parsed = Instant.parse(value);
            if (!parsed.toString().equals(value)) throw invalid();
            return parsed;
        } catch (RuntimeException failure) { throw invalid(); }
    }
    private static Instant nullableInstant(String value) { return value == null ? null : instant(value); }
    private static void nullable(PreparedStatement sql, int index, String value) throws SQLException {
        if (value == null) sql.setNull(index, Types.VARCHAR); else sql.setString(index, value);
    }
    private static void nullableInteger(PreparedStatement sql, int index, Integer value) throws SQLException {
        if (value == null) sql.setNull(index, Types.INTEGER); else sql.setInt(index, value);
    }
    private static void nullableLong(PreparedStatement sql, int index, Long value) throws SQLException {
        if (value == null) sql.setNull(index, Types.BIGINT); else sql.setLong(index, value);
    }
    private static byte[] uuidBytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
    private static UUID uuid(byte[] value) {
        if (value == null || value.length != 16) throw invalid();
        var bytes = ByteBuffer.wrap(value);
        return new UUID(bytes.getLong(), bytes.getLong());
    }
    private static IllegalStateException invalid() { return new com.fms.tenant.TenantLifecycleFenceException("密码会话存储事实不可核"); }

    static final class LockedSession implements AutoCloseable {
        private final PrimaryTransactionContexts.CurrentTransaction bound;
        private final Connection connection;
        private final PasswordSessionState before;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;
        private boolean consumed;
        private LockedSession(PrimaryTransactionContexts.CurrentTransaction bound, Connection connection,
            PasswordSessionState before) {
            this.bound = bound;
            this.connection = connection;
            this.before = before;
        }
        PasswordSessionState state() { requireBound(); return before; }
        private PasswordSessionState consume() {
            requireBound();
            if (consumed) throw invalid();
            consumed = true;
            return before;
        }
        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw invalid();
            bound.assertBound(connection);
        }
        @Override public void close() { active = false; bound.close(); }
    }
}
