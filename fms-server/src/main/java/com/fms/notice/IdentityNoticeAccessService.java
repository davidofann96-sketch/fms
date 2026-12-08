package com.fms.notice;

import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantLifecycleFenceException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 平台本人通知能力；身份来自独立公共用户行及其资料投影。 */
@Service
public class IdentityNoticeAccessService {
    private final DataSource source;
    private final IdentityNoticeAccessMapper identities;

    public IdentityNoticeAccessService(DataSource source, IdentityNoticeAccessMapper identities) {
        this.source = source;
        this.identities = identities;
    }

    public Access forCurrentUser() {
        JwtUserPrincipal principal = currentPlatformIdentity();
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        Thread thread = Thread.currentThread();
        List<Long> locked;
        try { locked = identities.lockPlatformIdentityUser(principal.userId()); }
        catch (RuntimeException failure) { throw rejected(); }
        if (locked == null || locked.size() != 1 || !Long.valueOf(principal.userId()).equals(locked.get(0))) throw rejected();
        requireUnchanged(principal, thread, holder, connection);
        List<IdentityNoticeSubjectRow> profiles;
        try { profiles = identities.findPlatformIdentityProfile(principal.userId()); }
        catch (RuntimeException failure) { throw rejected(); }
        requireUnchanged(principal, thread, holder, connection);
        if (profiles == null || profiles.size() != 1 || !matches(principal, profiles.get(0))) throw rejected();
        return new Access(source, principal, holder, connection);
    }

    private void requireUnchanged(JwtUserPrincipal principal, Thread thread,
        ConnectionHolder holder, Connection connection) {
        if (currentPlatformIdentity() != principal || Thread.currentThread() != thread
            || requireWritableTransaction(source) != holder || holder.getConnection() != connection) throw rejected();
    }

    private static boolean matches(JwtUserPrincipal principal, IdentityNoticeSubjectRow row) {
        if (row == null || !Long.valueOf(principal.userId()).equals(row.userId())
            || !Integer.valueOf(1).equals(row.enabled()) || !Integer.valueOf(0).equals(row.deleted())) return false;
        byte[] username = row.usernameBytes();
        if (username == null || username.length == 0 || username.length > 256) return false;
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(principal.username()));
            if (encoded.remaining() > 256) return false;
            byte[] expected = new byte[encoded.remaining()];
            encoded.get(expected);
            return Arrays.equals(expected, username);
        } catch (CharacterCodingException failure) {
            return false;
        }
    }

    private static JwtUserPrincipal currentPlatformIdentity() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)
            || principal.userId() <= 0 || principal.username() == null || principal.username().isBlank()
            || !"system".equals(principal.tenantCode()) || !"system".equals(principal.homeTenantCode())
            || principal.isCrossTenant()) throw rejected();
        return principal;
    }

    private static ConnectionHolder requireWritableTransaction(DataSource source) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !(TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder)) throw rejected();
        try {
            Connection connection = holder.getConnection();
            if (connection.getAutoCommit() || connection.isReadOnly()
                || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) throw rejected();
        } catch (SQLException failure) { throw rejected(); }
        return holder;
    }

    private static TenantLifecycleFenceException rejected() {
        return new TenantLifecycleFenceException("平台本人通知身份或主事务已失效");
    }

    public static final class Access implements NoticeOwnAccess {
        private final DataSource source;
        private final JwtUserPrincipal principal;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread thread;
        private boolean active = true;
        private final TransactionSynchronization binding = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };
        private Access(DataSource source, JwtUserPrincipal principal, ConnectionHolder holder, Connection connection) {
            this.source = source;
            this.principal = principal;
            this.holder = holder;
            this.connection = connection;
            this.thread = Thread.currentThread();
            TransactionSynchronizationManager.registerSynchronization(binding);
        }
        public String getNoticeTable() { requireBinding(); return "platform_identity_notice"; }
        public String getNoticePreferenceTable() { requireBinding(); return "platform_identity_notice_preference"; }
        public String getNoticeChannelPreferenceTable() { requireBinding(); return "platform_identity_notice_channel_preference"; }
        public String getLogicalTenantCode() { requireBinding(); return "system"; }
        public long getNoticeUserId() { requireBinding(); return principal.userId(); }

        private void requireBinding() {
            if (!active || Thread.currentThread() != thread || currentPlatformIdentity() != principal
                || requireWritableTransaction(source) != holder || holder.getConnection() != connection
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(sync -> sync == binding)) throw rejected();
        }
    }
}
